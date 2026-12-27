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

const port = 7411

type Config struct {
	Region  *tailcfg.DERPRegion
	NodeKey string
	PSK     string
	Allow   func(nodeKey string) bool
}

type Listener struct {
	srv  *tailcat.Server
	ln   net.Listener
	once sync.Once
}

func discard(string, ...any) {}

func Listen(ctx context.Context, cfg Config) (*Listener, error) {
	s := &tailcat.Server{Logf: discard, Region: cfg.Region}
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

func (l *Listener) Address() string { return string(l.srv.TailcatAddr()) }

type Saved struct {
	NodeKey string              `json:"key"`
	PSK     string              `json:"psk"`
	Region  *tailcfg.DERPRegion `json:"region"`
}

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
		return nil, fail.New(fail.CoordinationFailed, "couldn't reach the peer over Tailcat")
	}
	return &channel{Channel: coordination.OnConn(c, "tailcat"), cl: cl}, nil
}
