// Package session turns a coordination channel into an authenticated, direct
// QUIC connection.
//
// A session lasts as long as one ICE path. After a network change, callers
// connect again over the same coordination channel, which gathers fresh
// candidates and does a fresh handshake.
package session

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"io"
	"net"
	"sync"
	"time"

	"github.com/pion/ice/v4"
	"github.com/quic-go/quic-go"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/icepath"
	"github.com/tamrakar/relay/native/relaynet/identity"
	"github.com/tamrakar/relay/native/relaynet/quicpath"
)

type State string

const (
	Coordinating State = "coordinating"
	Gathering    State = "gathering"
	Checking     State = "checking"
	Establishing State = "establishing"
	Connected    State = "connected"
	// Paused means the path stopped answering: payload is withheld until ICE
	// recovers, or the session fails.
	Paused State = "paused"
	Ended  State = "closed"
)

type Config struct {
	Identity *identity.Identity
	// Peer is the expected device. A responder may leave it empty to learn it
	// from the offer: the session is then authenticated as that device, and
	// the caller must check Session.Peer before trusting it.
	Peer identity.DeviceID
	// Initiator sends the ICE offer and acts as the QUIC client. Exactly one
	// side must set it.
	Initiator bool
	ICE       icepath.Config
	// OnState is called for each change, one at a time, and must not block.
	OnState func(State)
}

// Timing records monotonic phase durations.
type Timing struct {
	Coordination time.Duration `json:"coordinationNs"`
	ICE          time.Duration `json:"iceNs"`
	QUIC         time.Duration `json:"quicNs"`
}

// Session is a connected peer.
type Session struct {
	*quicpath.Conn
	agent  *icepath.Agent
	gate   *quicpath.PacketConn
	timing Timing
	peer   identity.DeviceID

	mu      sync.Mutex
	path    icepath.Path
	state   State
	onState func(State)

	closeOnce sync.Once
	ended     chan struct{}
	cause     error
}

func newSessionID() string {
	var b [16]byte
	_, _ = rand.Read(b[:]) // never fails
	return hex.EncodeToString(b[:])
}

// Connect negotiates a session over ch. It doesn't close ch.
func Connect(ctx context.Context, cfg Config, ch coordination.Channel) (_ *Session, err error) {
	if cfg.Identity == nil || cfg.Initiator && cfg.Peer == "" {
		return nil, fail.New(fail.InvalidArgument, "identity and peer are required")
	}
	if cfg.Peer == cfg.Identity.ID() {
		return nil, fail.New(fail.InvalidArgument, "can't connect to self")
	}
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)

	agent, err := icepath.New(cfg.ICE)
	if err != nil {
		return nil, err
	}
	s := &Session{agent: agent, onState: cfg.OnState, ended: make(chan struct{})}
	var id string
	defer func() {
		if err == nil {
			return
		}
		// Prefer the reason the attempt was abandoned over the "cancelled"
		// it caused.
		if c, ok := errors.AsType[*fail.Error](context.Cause(ctx)); ok {
			err = c
		}
		if _, ok := errors.AsType[*fail.Error](err); !ok {
			err = fail.Wrap(fail.CodeOf(err), "connecting", err)
		}
		if id != "" {
			sctx, done := context.WithTimeout(context.WithoutCancel(ctx), time.Second)
			_ = ch.Send(sctx, coordination.Signal{Session: id, Type: coordination.Failed, Code: int(fail.CodeOf(err))})
			done()
		}
		agent.Close()
		s.setState(Ended)
	}()

	start := time.Now()
	s.setState(Coordinating)
	ufrag, pwd, err := agent.GetLocalUserCredentials()
	if err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "reading ICE credentials", err)
	}
	sig := func(t coordination.Type) coordination.Signal {
		return coordination.Signal{Session: id, Type: t}
	}
	creds := func(t coordination.Type) error {
		m := sig(t)
		m.Ufrag, m.Pwd = ufrag, pwd
		if t == coordination.Offer {
			m.Device = string(cfg.Identity.ID())
		}
		return ch.Send(ctx, m)
	}

	var remote coordination.Signal
	var early []coordination.Signal
	if cfg.Initiator {
		id = newSessionID()
		if err := creds(coordination.Offer); err != nil {
			return nil, err
		}
		for remote.Type != coordination.Answer {
			if remote, err = ch.Recv(ctx); err != nil {
				return nil, err
			}
			if remote.Session != id { // left over from an earlier attempt
				remote = coordination.Signal{}
				continue
			}
			switch remote.Type {
			case coordination.Failed, coordination.Cancel:
				return nil, remoteFailure(remote)
			case coordination.Candidate, coordination.EndOfCandidates:
				early = append(early, remote)
			}
		}
	} else {
		for remote.Type != coordination.Offer {
			if remote, err = ch.Recv(ctx); err != nil {
				return nil, err
			}
		}
		id = remote.Session
		claimed := identity.DeviceID(remote.Device)
		if cfg.Peer == "" {
			cfg.Peer = claimed
		}
		if claimed != cfg.Peer || claimed == cfg.Identity.ID() {
			return nil, fail.New(fail.AuthenticationFailed, "offer is from an unexpected device")
		}
		if err := creds(coordination.Answer); err != nil {
			return nil, err
		}
	}
	s.peer = cfg.Peer
	s.timing.Coordination = time.Since(start)

	// Trickle: candidates go out as they're found.
	s.setState(Gathering)
	iceStart := time.Now()
	out := make(chan coordination.Signal, 64)
	if err := agent.OnCandidate(func(c ice.Candidate) {
		m := sig(coordination.EndOfCandidates)
		if c != nil {
			m.Type, m.Candidate = coordination.Candidate, c.Marshal()
		} else if agent.Denied() {
			// Nothing can connect without a socket, so don't wait for a timeout.
			cancel(fail.New(fail.DisallowedPath, "the system doesn't allow direct sockets"))
			return
		}
		select {
		case out <- m:
		case <-ctx.Done():
		}
	}); err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "watching candidates", err)
	}
	iceFailed := make(chan struct{})
	var iceOnce sync.Once
	if err := agent.OnConnectionStateChange(func(st ice.ConnectionState) {
		if st == ice.ConnectionStateFailed {
			iceOnce.Do(func() { close(iceFailed) })
		}
		s.iceState(st)
	}); err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "watching ICE state", err)
	}
	if err := agent.OnSelectedCandidatePairChange(s.pairChanged); err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "watching the selected path", err)
	}

	sigCtx, stopSignals := context.WithCancel(ctx)
	var wg sync.WaitGroup
	defer func() { stopSignals(); wg.Wait() }()
	wg.Go(func() {
		for {
			select {
			case m := <-out:
				if err := ch.Send(sigCtx, m); err != nil {
					return // the receive side reports a dead channel
				}
			case <-sigCtx.Done():
				return
			}
		}
	})
	wg.Go(func() {
		for _, m := range early {
			if m.Type == coordination.Candidate {
				_ = agent.AddRemote(m.Candidate)
			}
		}
		for {
			m, err := ch.Recv(sigCtx)
			if err != nil {
				// ICE may still succeed with what it has, so losing the
				// channel now isn't fatal by itself.
				return
			}
			if m.Session != id {
				continue
			}
			switch m.Type {
			case coordination.Candidate:
				_ = agent.AddRemote(m.Candidate)
			case coordination.Failed, coordination.Cancel:
				cancel(remoteFailure(m))
				return
			}
		}
	})
	wg.Go(func() {
		select {
		case <-iceFailed:
			cancel(noPath(agent, "no direct path between the devices"))
		case <-sigCtx.Done():
		}
	})

	if err := agent.GatherCandidates(); err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "gathering candidates", err)
	}
	s.setState(Checking)
	var conn *ice.Conn
	if cfg.Initiator {
		conn, err = agent.Dial(ctx, remote.Ufrag, remote.Pwd)
	} else {
		conn, err = agent.Accept(ctx, remote.Ufrag, remote.Pwd)
	}
	if err != nil {
		if ctx.Err() != nil {
			// Out of time with checks still running means no path was found.
			if errors.Is(context.Cause(ctx), context.DeadlineExceeded) {
				return nil, noPath(agent, "no direct path found in time")
			}
			return nil, ctx.Err()
		}
		return nil, fail.Wrap(fail.ICEFailed, "ICE", err)
	}
	pair, err := agent.GetSelectedCandidatePair()
	if err != nil || pair == nil {
		return nil, fail.New(fail.ICEFailed, "no candidate pair selected")
	}
	path, err := agent.Verify(pair.Local, pair.Remote)
	if err != nil {
		return nil, err
	}
	s.timing.ICE = time.Since(iceStart)

	s.setState(Establishing)
	quicStart := time.Now()
	gate := quicpath.NewPacketConn(conn)
	s.mu.Lock()
	s.path, s.gate = path, gate
	s.mu.Unlock()
	if cfg.Initiator {
		s.Conn, err = quicpath.Dial(ctx, gate, cfg.Identity, cfg.Peer)
	} else {
		s.Conn, err = quicpath.Accept(ctx, gate, cfg.Identity, cfg.Peer)
	}
	if err != nil {
		return nil, err
	}
	if err := s.confirm(ctx, cfg.Initiator); err != nil {
		s.Conn.Close(uint64(fail.CodeOf(err)), "")
		return nil, err
	}
	s.timing.QUIC = time.Since(quicStart)
	s.setState(Connected)
	go s.watch()
	return s, nil
}

const confirmByte = 1

// confirm makes both sides agree the handshake finished. In TLS 1.3 a client
// is done before the server has checked the client's certificate, so without
// this a rejected client would briefly believe it's connected.
func (s *Session) confirm(ctx context.Context, initiator bool) error {
	wrap := func(err error) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if te, ok := errors.AsType[*quic.TransportError](err); ok && te.ErrorCode.IsCryptoError() {
			return fail.Wrap(fail.AuthenticationFailed, "peer refused this device", err)
		}
		return fail.Wrap(fail.QUICHandshakeFailed, "confirming connection", err)
	}
	if !initiator {
		st, err := s.OpenUniStreamSync(ctx)
		if err != nil {
			return wrap(err)
		}
		if _, err := st.Write([]byte{confirmByte}); err != nil {
			return wrap(err)
		}
		return st.Close()
	}
	st, err := s.AcceptUniStream(ctx)
	if err != nil {
		return wrap(err)
	}
	stop := context.AfterFunc(ctx, func() { st.CancelRead(0) })
	defer stop()
	b, err := io.ReadAll(io.LimitReader(st, 2))
	if err != nil {
		return wrap(err)
	}
	if len(b) != 1 || b[0] != confirmByte {
		return fail.New(fail.ProtocolIncompatible, "unexpected connection confirmation")
	}
	return nil
}

func remoteFailure(m coordination.Signal) error {
	if m.Type == coordination.Cancel {
		return fail.New(fail.Cancelled, "peer cancelled")
	}
	c := fail.Code(m.Code)
	if c < fail.Internal || c > fail.NoPhysicalInterface {
		c = fail.Internal
	}
	return fail.New(c, "peer reported a failure")
}

func (s *Session) setState(st State) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.state == st || s.state == Ended {
		return
	}
	s.state = st
	if s.onState != nil {
		s.onState(st)
	}
}

func (s *Session) iceState(st ice.ConnectionState) {
	s.mu.Lock()
	gate, cur := s.gate, s.state
	s.mu.Unlock()
	if gate == nil {
		return
	}
	switch st {
	case ice.ConnectionStateDisconnected:
		gate.SetOpen(false)
		if cur == Connected {
			s.setState(Paused)
		}
	case ice.ConnectionStateConnected, ice.ConnectionStateCompleted:
		pair, err := s.agent.GetSelectedCandidatePair()
		if err == nil && pair != nil {
			s.pairChanged(pair.Local, pair.Remote)
		}
		if cur == Paused {
			s.setState(Connected)
		}
	case ice.ConnectionStateFailed:
		gate.SetOpen(false)
		go s.end(fail.New(fail.DirectPathUnavailable, "the direct path was lost"))
	}
}

// pairChanged withholds payload until the newly selected path is verified.
func (s *Session) pairChanged(local, remote ice.Candidate) {
	s.mu.Lock()
	gate := s.gate
	s.mu.Unlock()
	if gate == nil {
		return // Connect verifies the first pair
	}
	gate.SetOpen(false)
	path, err := s.agent.Verify(local, remote)
	if err != nil {
		go s.end(err)
		return
	}
	s.mu.Lock()
	s.path = path
	s.mu.Unlock()
	gate.SetOpen(true)
}

func (s *Session) watch() {
	<-s.Conn.Context().Done()
	s.end(fail.Wrap(fail.Closed, "connection ended", context.Cause(s.Conn.Context())))
}

func (s *Session) end(cause error) {
	s.closeOnce.Do(func() {
		s.mu.Lock()
		s.cause = cause
		s.mu.Unlock()
		if s.Conn != nil {
			s.Conn.Close(0, "")
		}
		s.agent.Close()
		s.setState(Ended)
		close(s.ended)
	})
}

// Close ends the session and frees its sockets.
func (s *Session) Close() error {
	s.end(fail.New(fail.Closed, "closed locally"))
	return nil
}

// Done is closed when the session has ended; Err then says why.
func (s *Session) Done() <-chan struct{} { return s.ended }

func (s *Session) Err() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.cause
}

func (s *Session) Path() icepath.Path {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.path
}

// Peer is the authenticated device at the other end.
func (s *Session) Peer() identity.DeviceID { return s.peer }

func (s *Session) Timing() Timing { return s.timing }

// RTT is QUIC's smoothed round-trip estimate.
func (s *Session) RTT() time.Duration { return s.ConnectionStats().SmoothedRTT }

var _ net.PacketConn = (*quicpath.PacketConn)(nil)

// noPath says why no path was found: a VPN in the way is something the user can
// change.
func noPath(a *icepath.Agent, msg string) error {
	if a.Rerouted() {
		return fail.New(fail.DisallowedPath, "a VPN would carry the traffic")
	}
	return fail.New(fail.DirectPathUnavailable, msg)
}
