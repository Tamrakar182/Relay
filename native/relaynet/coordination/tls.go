package coordination

import (
	"context"
	"crypto/tls"
	"net"
	"net/netip"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

// Listener accepts signaling channels from known devices over TCP. It serves
// both the LAN and an existing Tailscale network: neither network is trusted,
// so both ends authenticate with their device keys first.
type Listener struct {
	ln    net.Listener
	id    *identity.Identity
	allow func(identity.DeviceID) bool
	out   chan Accepted
	done  chan struct{}
	stop  context.CancelFunc
}

// Accepted is an authenticated incoming channel.
type Accepted struct {
	Channel
	Peer identity.DeviceID
}

const handshakeTimeout = 5 * time.Second

// Listen starts a listener on address, such as ":0".
func Listen(id *identity.Identity, address string, allow func(identity.DeviceID) bool) (*Listener, error) {
	if allow == nil {
		return nil, fail.New(fail.InvalidArgument, "a device check is required")
	}
	ln, err := net.Listen("tcp", address)
	if err != nil {
		return nil, fail.Wrap(fail.CoordinationFailed, "listening", err)
	}
	ctx, stop := context.WithCancel(context.Background())
	l := &Listener{ln: ln, id: id, allow: allow, out: make(chan Accepted), done: make(chan struct{}), stop: stop}
	go l.serve(ctx)
	return l, nil
}

// Port returns the TCP port to advertise.
func (l *Listener) Port() int { return l.ln.Addr().(*net.TCPAddr).Port }

func (l *Listener) serve(ctx context.Context) {
	defer close(l.done)
	slots := make(chan struct{}, 16) // bounds unauthenticated connections
	for {
		c, err := l.ln.Accept()
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			select { // for example, out of file descriptors
			case <-time.After(100 * time.Millisecond):
				continue
			case <-ctx.Done():
				return
			}
		}
		select {
		case slots <- struct{}{}:
		default:
			c.Close()
			continue
		}
		go func() {
			defer func() { <-slots }()
			hctx, cancel := context.WithTimeout(ctx, handshakeTimeout)
			defer cancel()
			var peer identity.DeviceID
			tc := tls.Server(c, l.id.TLSFor(func(id identity.DeviceID) bool { peer = id; return l.allow(id) }))
			if tc.HandshakeContext(hctx) != nil {
				c.Close()
				return
			}
			ch := OnConn(tc, methodFor(c.RemoteAddr()))
			select {
			case l.out <- Accepted{ch, peer}:
			case <-ctx.Done():
				ch.Close()
			}
		}()
	}
}

// Accept returns the next authenticated channel.
func (l *Listener) Accept(ctx context.Context) (Accepted, error) {
	select {
	case a := <-l.out:
		return a, nil
	case <-ctx.Done():
		return Accepted{}, ctx.Err()
	case <-l.done:
		return Accepted{}, fail.New(fail.Closed, "listener closed")
	}
}

func (l *Listener) Close() error {
	l.stop()
	return l.ln.Close()
}

// Dial opens a channel to peer at a host:port address.
func Dial(ctx context.Context, id *identity.Identity, address string, peer identity.DeviceID) (Channel, error) {
	c, err := (&net.Dialer{}).DialContext(ctx, "tcp", address)
	if err != nil {
		if ctx.Err() != nil {
			return nil, fail.Wrap(fail.CodeOf(ctx.Err()), "dialing", ctx.Err())
		}
		return nil, fail.New(fail.CoordinationFailed, "peer unreachable")
	}
	tc := tls.Client(c, id.TLS(peer))
	hctx, cancel := context.WithTimeout(ctx, handshakeTimeout)
	defer cancel()
	if err := tc.HandshakeContext(hctx); err != nil {
		c.Close()
		return nil, fail.Wrap(fail.AuthenticationFailed, "device handshake", err)
	}
	return OnConn(tc, methodFor(c.RemoteAddr())), nil
}

var tailscale4, tailscale6 = netip.MustParsePrefix("100.64.0.0/10"), netip.MustParsePrefix("fd7a:115c:a1e0::/48")

// methodFor labels a channel for diagnostics.
func methodFor(a net.Addr) string {
	if t, ok := a.(*net.TCPAddr); ok {
		ip := t.AddrPort().Addr().Unmap()
		if tailscale4.Contains(ip) || tailscale6.Contains(ip) {
			return "system-tailscale"
		}
	}
	return "lan"
}
