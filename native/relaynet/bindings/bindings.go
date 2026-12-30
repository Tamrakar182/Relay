package main

/*
#include <stdint.h>
*/
import "C"

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"

	"github.com/quic-go/quic-go"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/icepath"
	"github.com/tamrakar/relay/native/relaynet/identity"
	"github.com/tamrakar/relay/native/relaynet/route"
	"github.com/tamrakar/relay/native/relaynet/session"
)

const abiVersion = 2

func main() {}

var (
	mu      sync.Mutex
	next    int64
	objects = map[int64]any{}

	interfaces []route.Interface
	haveIfs    bool
)

func put(v any) C.int64_t {
	mu.Lock()
	defer mu.Unlock()
	next++
	objects[next] = v
	return C.int64_t(next)
}

func get[T any](h C.int64_t) (T, error) {
	mu.Lock()
	defer mu.Unlock()
	v, ok := objects[int64(h)].(T)
	if !ok {
		return v, fail.New(fail.InvalidArgument, "unknown handle")
	}
	return v, nil
}

func code(err error) C.int64_t { return -C.int64_t(fail.CodeOf(err)) }

func view(p unsafe.Pointer, n C.int64_t) []byte {
	if p == nil || n <= 0 {
		return nil
	}
	return unsafe.Slice((*byte)(p), int(n))
}

func fill(p unsafe.Pointer, n C.int64_t, b []byte) C.int64_t {
	copy(view(p, n), b)
	return C.int64_t(len(b))
}

type ctxObj struct {
	context.Context
	cancel context.CancelFunc
}

//export rn_abi_version
func rn_abi_version() C.int64_t { return abiVersion }

//export rn_live_handles
func rn_live_handles() C.int64_t {
	mu.Lock()
	defer mu.Unlock()
	return C.int64_t(len(objects))
}

//export rn_free
func rn_free(h C.int64_t) {
	mu.Lock()
	v := objects[int64(h)]
	delete(objects, int64(h))
	mu.Unlock()
	switch v := v.(type) {
	case *ctxObj:
		v.cancel()
	case *stream:
		v.release()
	case *sessionObj:
		v.Close()
	case io.Closer:
		v.Close()
	}
}

//export rn_context_new
func rn_context_new(timeoutMs C.int64_t) C.int64_t {
	c := &ctxObj{}
	if timeoutMs > 0 {
		c.Context, c.cancel = context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	} else {
		c.Context, c.cancel = context.WithCancel(context.Background())
	}
	return put(c)
}

//export rn_context_cancel
func rn_context_cancel(h C.int64_t) {
	if c, err := get[*ctxObj](h); err == nil {
		c.cancel()
	}
}

//export rn_identity_generate
func rn_identity_generate(out unsafe.Pointer, n C.int64_t) C.int64_t {
	id, err := identity.Generate()
	if err != nil {
		return code(err)
	}
	return fill(out, n, id.Seed())
}

//export rn_identity_open
func rn_identity_open(seed unsafe.Pointer, n C.int64_t) C.int64_t {
	id, err := identity.FromSeed(view(seed, n))
	if err != nil {
		return code(err)
	}
	return put(id)
}

//export rn_identity_id
func rn_identity_id(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	id, err := get[*identity.Identity](h)
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(id.ID()))
}

//export rn_set_interfaces
func rn_set_interfaces(p unsafe.Pointer, n C.int64_t) C.int64_t {
	var in []struct {
		Name   string         `json:"name"`
		Index  int            `json:"index"`
		MTU    int            `json:"mtu"`
		Addrs  []netip.Prefix `json:"addrs"`
		Handle int64          `json:"handle"`
		Medium route.Medium   `json:"medium"`
	}
	if json.Unmarshal(view(p, n), &in) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	list := make([]route.Interface, len(in))
	for i, v := range in {
		list[i] = route.Interface{Name: v.Name, Index: v.Index, MTU: v.MTU, Addrs: v.Addrs, NetworkHandle: v.Handle, Medium: v.Medium}
	}
	mu.Lock()
	interfaces, haveIfs = list, true
	var watching []networkWatcher
	for _, o := range objects {
		if w, ok := o.(networkWatcher); ok {
			watching = append(watching, w)
		}
	}
	mu.Unlock()
	for _, w := range watching {
		w.NetworkChanged()
	}
	return 0
}

type networkWatcher interface{ NetworkChanged() }

func provider() route.Provider {
	mu.Lock()
	defer mu.Unlock()
	if !haveIfs {
		return nil
	}
	return func() ([]route.Interface, error) {
		mu.Lock()
		defer mu.Unlock()
		return append([]route.Interface(nil), interfaces...), nil
	}
}

type allowList struct {
	mu  sync.Mutex
	any bool
	ids map[identity.DeviceID]bool
}

func (a *allowList) has(id identity.DeviceID) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.any || a.ids[id]
}

type acceptor interface {
	accept(ctx context.Context) (coordination.Channel, identity.DeviceID, error)
	io.Closer
}

type tcpListener struct {
	*coordination.Listener
	allow *allowList
}

func (l tcpListener) accept(ctx context.Context) (coordination.Channel, identity.DeviceID, error) {
	a, err := l.Accept(ctx)
	return a.Channel, a.Peer, err
}

type channelObj struct {
	coordination.Channel
	peer identity.DeviceID
}

//export rn_listen
func rn_listen(id C.int64_t, addr unsafe.Pointer, n C.int64_t) C.int64_t {
	ident, err := get[*identity.Identity](id)
	if err != nil {
		return code(err)
	}
	al := &allowList{}
	l, err := coordination.Listen(ident, string(view(addr, n)), al.has)
	if err != nil {
		return code(err)
	}
	return put(tcpListener{l, al})
}

//export rn_listener_port
func rn_listener_port(h C.int64_t) C.int64_t {
	l, err := get[tcpListener](h)
	if err != nil {
		return code(err)
	}
	return C.int64_t(l.Port())
}

//export rn_listener_allow
func rn_listener_allow(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	l, err := get[tcpListener](h)
	if err != nil {
		return code(err)
	}
	var raw []string
	if json.Unmarshal(view(p, n), &raw) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	ids := map[identity.DeviceID]bool{}
	anyone := false
	for _, s := range raw {
		if s == "*" {
			anyone = true
			continue
		}
		id, err := identity.ParseID(s)
		if err != nil {
			return code(err)
		}
		ids[id] = true
	}
	l.allow.mu.Lock()
	l.allow.ids, l.allow.any = ids, anyone
	l.allow.mu.Unlock()
	return 0
}

//export rn_accept
func rn_accept(ctx, h C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	l, err := get[acceptor](h)
	if err != nil {
		return code(err)
	}
	ch, peer, err := l.accept(c)
	if err != nil {
		return code(err)
	}
	return put(&channelObj{ch, peer})
}

//export rn_dial
func rn_dial(ctx, id C.int64_t, addr unsafe.Pointer, an C.int64_t, peer unsafe.Pointer, pn C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	ident, err := get[*identity.Identity](id)
	if err != nil {
		return code(err)
	}
	pid, err := identity.ParseID(string(view(peer, pn)))
	if err != nil {
		return code(err)
	}
	ch, err := coordination.Dial(c, ident, string(view(addr, an)), pid)
	if err != nil {
		return code(err)
	}
	return put(&channelObj{ch, pid})
}

//export rn_channel_peer
func rn_channel_peer(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*channelObj](h)
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(c.peer))
}

//export rn_channel_method
func rn_channel_method(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*channelObj](h)
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(c.Method()))
}

type sessionObj struct {
	*session.Session
	log *stateLog
}

type stateLog struct {
	mu     sync.Mutex
	states []session.State
	wake   chan struct{}
}

func (l *stateLog) add(s session.State) {
	l.mu.Lock()
	l.states = append(l.states, s)
	if len(l.states) > 64 {
		l.states = l.states[1:]
	}
	l.mu.Unlock()
	select {
	case l.wake <- struct{}{}:
	default:
	}
}

var stateCodes = map[session.State]C.int64_t{
	session.Coordinating: 1, session.Gathering: 2, session.Checking: 3,
	session.Establishing: 4, session.Connected: 5, session.Paused: 6, session.Ended: 7,
}

//export rn_connect
func rn_connect(ctx, id, channel C.int64_t, peer unsafe.Pointer, pn C.int64_t, initiator C.int64_t, stunJSON unsafe.Pointer, sn C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	ident, err := get[*identity.Identity](id)
	if err != nil {
		return code(err)
	}
	ch, err := get[*channelObj](channel)
	if err != nil {
		return code(err)
	}
	pid := ch.peer
	if pn > 0 {
		if pid, err = identity.ParseID(string(view(peer, pn))); err != nil {
			return code(err)
		}
		if ch.peer != "" && ch.peer != pid {
			return -C.int64_t(fail.AuthenticationFailed)
		}
	}
	var stun []string
	if sn > 0 && json.Unmarshal(view(stunJSON, sn), &stun) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	log := &stateLog{wake: make(chan struct{}, 1)}
	s, err := session.Connect(c, session.Config{
		Identity: ident, Peer: pid, Initiator: initiator != 0, OnState: log.add,
		ICE: icepath.Config{STUN: stun, Policy: route.Policy{Provider: provider()}},
	}, ch)
	if err != nil {
		return code(err)
	}
	return put(&sessionObj{s, log})
}

//export rn_session_next_state
func rn_session_next_state(ctx, h C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	for {
		s.log.mu.Lock()
		if len(s.log.states) > 0 {
			st := s.log.states[0]
			s.log.states = s.log.states[1:]
			s.log.mu.Unlock()
			return stateCodes[st]
		}
		s.log.mu.Unlock()
		select {
		case <-s.log.wake:
		case <-c.Done():
			return code(c.Err())
		}
	}
}

//export rn_session_peer
func rn_session_peer(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(s.Peer()))
}

//export rn_session_info
func rn_session_info(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	st := s.ConnectionStats()
	end := 0
	if e := s.Err(); e != nil {
		end = int(fail.CodeOf(e))
	}
	b, err := json.Marshal(struct {
		Path          icepath.Path   `json:"path"`
		Timing        session.Timing `json:"timing"`
		RTT           time.Duration  `json:"rttNs"`
		BytesSent     uint64         `json:"bytesSent"`
		BytesReceived uint64         `json:"bytesReceived"`
		PacketsSent   uint64         `json:"packetsSent"`
		PacketsLost   uint64         `json:"packetsLost"`
		EndCode       int            `json:"endCode"`
	}{s.Path(), s.Timing(), st.SmoothedRTT, uint64(st.BytesSent), uint64(st.BytesReceived), uint64(st.PacketsSent), uint64(st.PacketsLost), end})
	if err != nil {
		return code(err)
	}
	return fill(out, n, b)
}

type stream struct {
	r interface {
		io.Reader
		CancelRead(quic.StreamErrorCode)
	}
	w interface {
		io.WriteCloser
		CancelWrite(quic.StreamErrorCode)
		SetPriority(urgency int8, incremental bool)
	}
	finished atomic.Bool
}

func (s *stream) abort() {
	if s.r != nil {
		s.r.CancelRead(0)
	}
	if s.w != nil {
		s.w.CancelWrite(0)
	}
}

func (s *stream) release() {
	if s.r != nil {
		s.r.CancelRead(0)
	}
	if s.w != nil && !s.finished.Load() {
		s.w.CancelWrite(0)
	}
}

func streamCode(err error) C.int64_t {
	if _, ok := errors.AsType[*quic.StreamError](err); ok {
		return -C.int64_t(fail.Cancelled)
	}
	if _, ok := errors.AsType[*fail.Error](err); !ok && !errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded) {
		return -C.int64_t(fail.Closed)
	}
	return code(err)
}

//export rn_stream_open
func rn_stream_open(ctx, h, uni C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	if uni != 0 {
		st, err := s.OpenUniStreamSync(c)
		if err != nil {
			return streamCode(err)
		}
		return put(&stream{w: st})
	}
	st, err := s.OpenStreamSync(c)
	if err != nil {
		return streamCode(err)
	}
	return put(&stream{r: st, w: st})
}

//export rn_stream_accept
func rn_stream_accept(ctx, h, uni C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	if uni != 0 {
		st, err := s.AcceptUniStream(c)
		if err != nil {
			return streamCode(err)
		}
		return put(&stream{r: st})
	}
	st, err := s.AcceptStream(c)
	if err != nil {
		return streamCode(err)
	}
	return put(&stream{r: st, w: st})
}

//export rn_stream_read
func rn_stream_read(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	s, err := get[*stream](h)
	if err != nil {
		return code(err)
	}
	b := view(p, n)
	if s.r == nil || len(b) == 0 {
		return -C.int64_t(fail.InvalidArgument)
	}
	for {
		k, err := s.r.Read(b)
		if k > 0 {
			return C.int64_t(k)
		}
		if err == io.EOF {
			return 0
		}
		if err != nil {
			return streamCode(err)
		}
	}
}

//export rn_stream_write
func rn_stream_write(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	s, err := get[*stream](h)
	if err != nil {
		return code(err)
	}
	if s.w == nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	k, err := s.w.Write(view(p, n))
	if err != nil {
		return streamCode(err)
	}
	return C.int64_t(k)
}

//export rn_stream_finish
func rn_stream_finish(h C.int64_t) C.int64_t {
	s, err := get[*stream](h)
	if err != nil {
		return code(err)
	}
	if s.w == nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	if err := s.w.Close(); err != nil {
		return streamCode(err)
	}
	s.finished.Store(true)
	return 0
}

//export rn_stream_abort
func rn_stream_abort(h C.int64_t) {
	if s, err := get[*stream](h); err == nil {
		s.abort()
	}
}

//export rn_stream_priority
func rn_stream_priority(h, urgency C.int64_t) C.int64_t {
	s, err := get[*stream](h)
	if err != nil {
		return code(err)
	}
	if s.w == nil || urgency < 0 || urgency > 7 {
		return -C.int64_t(fail.InvalidArgument)
	}
	s.w.SetPriority(int8(urgency), true)
	return 0
}

//export rn_datagram_send
func rn_datagram_send(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	sent, err := s.SendDatagram(view(p, n))
	if err != nil {
		return code(err)
	}
	if sent {
		return 1
	}
	return 0
}

//export rn_datagram_receive
func rn_datagram_receive(ctx, h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	s, err := get[*sessionObj](h)
	if err != nil {
		return code(err)
	}
	for {
		b, err := s.ReceiveDatagram(c)
		if err != nil {
			return streamCode(err)
		}
		if len(b) <= int(n) {
			return fill(p, n, b)
		}
	}
}
