// Command bindings is the native library's C interface.
//
// Rules of the interface:
//   - Objects are opaque int64 handles, never pointers. A stale handle gives
//     an error instead of a crash.
//   - Results are >= 0 on success and -fail.Code on failure.
//   - Calls block, so callers run them on worker threads and interrupt them
//     through a context handle. Go never calls back into the host runtime.
//   - Buffers belong to the caller and are used only during the call.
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

const abiVersion = 1

func main() {}

var (
	mu      sync.Mutex
	next    int64
	objects = map[int64]any{}

	// interfaces is set by hosts that can't enumerate them natively.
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

// fill copies b to the caller's buffer and returns its full length, so a
// caller with a short buffer can retry.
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

// rn_free releases a handle, closing what it refers to.
//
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

// rn_context_new makes a cancellation context; timeoutMs <= 0 means none.
//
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

// rn_identity_generate writes a new 32-byte secret seed.
//
//export rn_identity_generate
func rn_identity_generate(out unsafe.Pointer, n C.int64_t) C.int64_t {
	id, err := identity.Generate()
	if err != nil {
		return code(err)
	}
	return fill(out, n, id.Seed())
}

// rn_identity_open loads an identity from its seed.
//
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

// rn_set_interfaces replaces the interface list with a JSON array of
// {name, index, mtu, addrs: ["ip/bits"], handle}.
//
//export rn_set_interfaces
func rn_set_interfaces(p unsafe.Pointer, n C.int64_t) C.int64_t {
	var in []struct {
		Name   string         `json:"name"`
		Index  int            `json:"index"`
		MTU    int            `json:"mtu"`
		Addrs  []netip.Prefix `json:"addrs"`
		Handle int64          `json:"handle"`
	}
	if json.Unmarshal(view(p, n), &in) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	list := make([]route.Interface, len(in))
	for i, v := range in {
		list[i] = route.Interface{Name: v.Name, Index: v.Index, MTU: v.MTU, Addrs: v.Addrs, NetworkHandle: v.Handle}
	}
	mu.Lock()
	interfaces, haveIfs = list, true
	mu.Unlock()
	return 0
}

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

// allowList is the set of devices a listener admits.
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
	peer identity.DeviceID // empty if the coordination method doesn't prove it
}

// rn_listen starts authenticated TCP coordination on a host:port address. No
// device is admitted until rn_listener_allow is called.
//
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

// rn_listener_allow replaces the admitted devices with a JSON array of
// IDs. "*" admits any device, for pairing; rn_channel_peer still says which.
//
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

// rn_accept waits for the next signaling channel on any listener.
//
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

// rn_channel_peer writes the authenticated peer ID, or nothing if unknown.
//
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

// sessionObj buffers state changes so the host can wait for them.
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
	// Setup states are bounded; flapping isn't, so keep the latest.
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

// rn_connect negotiates a session over a channel, which stays open. stunJSON
// is an array of URIs, or empty for the default server. A responder may leave
// peer empty, then check rn_session_peer.
//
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

// rn_session_next_state waits for a state change and returns its number.
//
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

// rn_session_info writes JSON diagnostics without addresses or secrets.
//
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
		PacketsLost   uint64         `json:"packetsLost"`
		EndCode       int            `json:"endCode"`
	}{s.Path(), s.Timing(), st.SmoothedRTT, uint64(st.BytesSent), uint64(st.BytesReceived), uint64(st.PacketsLost), end})
	if err != nil {
		return code(err)
	}
	return fill(out, n, b)
}

// stream is bidirectional, or one half of that.
type stream struct {
	r interface {
		io.Reader
		CancelRead(quic.StreamErrorCode)
	}
	w interface {
		io.WriteCloser
		CancelWrite(quic.StreamErrorCode)
	}
	finished atomic.Bool
}

func (s *stream) abort() {
	if s.r != nil {
		s.r.CancelRead(0) // no effect after EOF
	}
	if s.w != nil {
		s.w.CancelWrite(0)
	}
}

// release drops the stream. Cancelling a finished write side would discard
// data the peer hasn't acknowledged yet, so that is left to complete.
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

// rn_stream_read reads up to n bytes and returns 0 at the end of the stream.
//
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

// rn_stream_write writes all n bytes, blocking for flow control.
//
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

// rn_stream_finish ends the sending side; buffered data is still delivered.
//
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

// rn_stream_abort interrupts blocked reads and writes on the stream.
//
//export rn_stream_abort
func rn_stream_abort(h C.int64_t) {
	if s, err := get[*stream](h); err == nil {
		s.abort()
	}
}
