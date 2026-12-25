// Package tailcatlink provides account-free remote coordination over Tailcat.
// It's separate because it accounts for most of the native library's size.
package tailcatlink

import (
	"context"
	"net"
	"sync"

	"github.com/tailscale/tailcat"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
)

// port is the port signaling uses inside the Tailcat tunnel.
const port = 7411

// Config configures account-free remote coordination.
type Config struct {
	// Region overrides the public relay map, for self-hosted relays and tests.
	Region *tailcfg.DERPRegion
	// NodeKey and PSK restore a persistent listener; empty makes new ones.
	NodeKey string
	PSK     string
	// Allow decides which client node keys may connect. Nil allows anyone who
	// has the address, which is only right for a short-lived invitation.
	Allow func(nodeKey string) bool
}

// Listener accepts signaling channels at a Tailcat address.
//
// The address contains a secret: treat it as a credential and never log it.
type Listener struct {
	srv  *tailcat.Server
	ln   net.Listener
	once sync.Once
}

// discard drops Tailcat's own logs, which include addresses and keys.
func discard(string, ...any) {}

// Listen starts a listener.
func Listen(ctx context.Context, cfg Config) (*Listener, error) {
	s := &tailcat.Server{Logf: discard, Region: cfg.Region}
	// Tailcat would generate missing keys too, but wouldn't tell us the result.
	s.Key, s.PresharedKey = key.NewNode(), tailcat.NewPresharedKey()
	if cfg.NodeKey != "" {
		if err := s.Key.UnmarshalText([]byte(cfg.NodeKey)); err != nil {
			return nil, fail.New(fail.InvalidArgument, "malformed Tailcat key")
		}
	}
	if cfg.PSK != "" {
		if err := s.PresharedKey.UnmarshalText([]byte(cfg.PSK)); err != nil {
			return nil, fail.New(fail.InvalidArgument, "malformed Tailcat pre-shared key")
		}
	}
	if allow := cfg.Allow; allow != nil {
		s.AllowClient = func(k key.NodePublic) bool { return allow(k.String()) }
	}
	ln, err := s.Listen(ctx, "tcp", ":7411")
	if err != nil {
		s.Close()
		return nil, fail.Wrap(fail.CoordinationFailed, "starting Tailcat", err)
	}
	return &Listener{srv: s, ln: ln}, nil
}

// Address returns the secret address to put in an invitation.
func (l *Listener) Address() string { return string(l.srv.TailcatAddr()) }

// Saved is what a listener needs to keep its address. It's secret.
type Saved struct {
	NodeKey string `json:"key"`
	PSK     string `json:"psk"`
	// Region is the relay description embedded in the address.
	Region *tailcfg.DERPRegion `json:"region"`
}

// Save returns the listener's persistent state.
func (l *Listener) Save() (Saved, error) {
	info, err := tailcat.ParseAddr(l.srv.TailcatAddr())
	if err != nil || len(info.Region) != 1 {
		return Saved{}, fail.New(fail.Internal, "unreadable Tailcat address")
	}
	k, err := l.srv.Key.MarshalText()
	if err != nil {
		return Saved{}, fail.New(fail.Internal, "encoding Tailcat key")
	}
	p, err := l.srv.PresharedKey.MarshalText()
	if err != nil {
		return Saved{}, fail.New(fail.Internal, "encoding Tailcat pre-shared key")
	}
	return Saved{NodeKey: string(k), PSK: string(p), Region: info.Region[0]}, nil
}

// Accept returns the next peer's channel.
func (l *Listener) Accept() (coordination.Channel, error) {
	c, err := l.ln.Accept()
	if err != nil {
		return nil, fail.Wrap(fail.Closed, "Tailcat listener closed", err)
	}
	return coordination.OnConn(c, "tailcat"), nil
}

func (l *Listener) Close() error {
	var err error
	l.once.Do(func() { l.ln.Close(); err = l.srv.Close() })
	return err
}

type channel struct {
	coordination.Channel
	cl *tailcat.Client
}

func (t *channel) Close() error {
	t.Channel.Close()
	return t.cl.Close()
}

// Dial opens a signaling channel to a listener's address. nodeKey may
// be empty for a one-off client identity.
func Dial(ctx context.Context, address, nodeKey string) (coordination.Channel, error) {
	cl := tailcat.NewClient(tailcat.Addr(address))
	cl.Logf = discard
	if nodeKey != "" {
		if err := cl.Key.UnmarshalText([]byte(nodeKey)); err != nil {
			return nil, fail.New(fail.InvalidArgument, "malformed Tailcat key")
		}
	}
	c, err := cl.DialTCPPort(ctx, port)
	if err != nil {
		cl.Close()
		if ctx.Err() != nil {
			return nil, fail.Wrap(fail.CodeOf(ctx.Err()), "dialing over Tailcat", ctx.Err())
		}
		// The library's error may quote the address, so it isn't passed on.
		return nil, fail.New(fail.CoordinationFailed, "couldn't reach the peer over Tailcat")
	}
	return &channel{Channel: coordination.OnConn(c, "tailcat"), cl: cl}, nil
}
