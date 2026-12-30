package session

import (
	"context"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/logging"
	"github.com/pion/stun/v4"
	"github.com/pion/transport/v5/vnet"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/icepath"
)

type simulated struct {
	a, b *vnet.Net
	cut  atomic.Bool
}

var (
	buildMu sync.Mutex
	coneNAT = vnet.NATType{MappingBehavior: vnet.EndpointIndependent, FilteringBehavior: vnet.EndpointAddrPortDependent, MappingLifeTime: time.Minute}
	symNAT  = vnet.NATType{MappingBehavior: vnet.EndpointAddrPortDependent, FilteringBehavior: vnet.EndpointAddrPortDependent, MappingLifeTime: time.Minute}
)

func simulate(t *testing.T, natA, natB vnet.NATType) *simulated {
	t.Helper()
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	buildMu.Lock()
	defer buildMu.Unlock()
	s := &simulated{}
	wan, err := vnet.NewRouter(&vnet.RouterConfig{LoggerFactory: logging.NewDefaultLoggerFactory(), CIDR: "1.2.3.0/24", QueueSize: 4096, MinDelay: 5 * time.Millisecond})
	must(err)
	side := func(cidr, wanIP, ip string, nat vnet.NATType) *vnet.Net {
		r, err := vnet.NewRouter(&vnet.RouterConfig{LoggerFactory: logging.NewDefaultLoggerFactory(), CIDR: cidr, StaticIPs: []string{wanIP}, NATType: &nat, QueueSize: 4096})
		must(err)
		n, err := vnet.NewNet(&vnet.NetConfig{StaticIPs: []string{ip}})
		must(err)
		must(r.AddNet(n))
		must(wan.AddRouter(r))
		return n
	}
	s.a = side("10.0.1.0/24", "1.2.3.10", "10.0.1.2", natA)
	s.b = side("10.0.2.0/24", "1.2.3.20", "10.0.2.2", natB)
	srv, err := vnet.NewNet(&vnet.NetConfig{StaticIPs: []string{"1.2.3.4"}})
	must(err)
	must(wan.AddNet(srv))
	wan.AddChunkFilter(func(vnet.Chunk) bool { return !s.cut.Load() })
	must(wan.Start())
	t.Cleanup(func() { wan.Stop() })
	pc, err := srv.ListenPacket("udp4", "1.2.3.4:3478")
	must(err)
	go func() {
		buf := make([]byte, 1500)
		for {
			n, from, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			req := &stun.Message{Raw: append([]byte(nil), buf[:n]...)}
			if req.Decode() != nil {
				continue
			}
			ua := from.(*net.UDPAddr)
			res, err := stun.Build(req, stun.BindingSuccess, &stun.XORMappedAddress{IP: ua.IP, Port: ua.Port}, stun.Fingerprint)
			if err == nil {
				pc.WriteTo(res.Raw, from)
			}
		}
	}()
	return s
}

func (s *simulated) configs(t *testing.T) (Config, Config) {
	a, b := configs(t, icepath.Config{STUN: []string{"stun:1.2.3.4:3478"}})
	a.ICE.SimulatedNet, b.ICE.SimulatedNet = s.a, s.b
	return a, b
}

func TestHolePunching(t *testing.T) {
	open := vnet.NATType{MappingBehavior: vnet.EndpointIndependent, FilteringBehavior: vnet.EndpointIndependent, MappingLifeTime: time.Minute}
	for name, nats := range map[string][2]vnet.NATType{
		"both port-restricted":    {coneNAT, coneNAT},
		"one symmetric, one open": {symNAT, open},
		"one open, one symmetric": {open, symNAT},
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			sim := simulate(t, nats[0], nats[1])
			ca, cb := pipe(t)
			c1, c2 := sim.configs(t)
			a, b := connected(t, ca, cb, c1, c2)
			if !a.Path().Simulated || (a.Path().LocalType == "host" && a.Path().RemoteType == "host") {
				t.Errorf("path = %+v", a.Path())
			}
			transfer(t, a, b, 1<<20)
		})
	}
}

func TestOneDeadSTUNServerDoesNotMatter(t *testing.T) {
	t.Parallel()
	sim := simulate(t, coneNAT, coneNAT)
	ca, cb := pipe(t)
	c1, c2 := sim.configs(t)
	for _, c := range []*Config{&c1, &c2} {
		c.ICE.STUN = []string{"stun:1.2.3.99:3478", "stun:1.2.3.4:3478"}
	}
	a, b := connected(t, ca, cb, c1, c2)
	if d := a.Timing().ICE; d > 3*time.Second {
		t.Errorf("ICE took %v", d)
	}
	transfer(t, a, b, 1<<20)
}

func TestSymmetricNATFailsClosed(t *testing.T) {
	t.Parallel()
	sim := simulate(t, symNAT, symNAT)
	ca, cb := pipe(t)
	c1, c2 := sim.configs(t)
	ctx, cancel := context.WithTimeout(t.Context(), 12*time.Second)
	defer cancel()
	ra, rb := connect(ctx, ca, cb, c1, c2)
	if fail.CodeOf(ra.err) != fail.DirectPathUnavailable || fail.CodeOf(rb.err) != fail.DirectPathUnavailable {
		t.Fatalf("got %v / %v", ra.err, rb.err)
	}
}

func TestShortOutagePausesAndRecovers(t *testing.T) {
	t.Parallel()
	sim := simulate(t, coneNAT, coneNAT)
	ca, cb := pipe(t)
	c1, c2 := sim.configs(t)
	w := watcher()
	c1.OnState = w.add
	a, b := connected(t, ca, cb, c1, c2)
	w.wait(t, Connected, time.Second)
	sim.cut.Store(true)
	w.wait(t, Paused, 10*time.Second)
	sent := a.gate.Dropped()
	go func() {
		st, err := a.OpenUniStream()
		if err == nil {
			st.Write([]byte("held back"))
			st.Close()
		}
	}()
	time.Sleep(500 * time.Millisecond)
	if a.gate.Dropped() == sent {
		t.Error("nothing was withheld while paused")
	}
	sim.cut.Store(false)
	w.wait(t, Connected, 8*time.Second)
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	st, err := b.AcceptUniStream(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if got, err := io.ReadAll(st); err != nil || string(got) != "held back" {
		t.Fatalf("%q %v", got, err)
	}
}

func TestLongOutageEndsThenReconnects(t *testing.T) {
	t.Parallel()
	sim := simulate(t, coneNAT, coneNAT)
	ca, cb := pipe(t)
	c1, c2 := sim.configs(t)
	a, b := connected(t, ca, cb, c1, c2)
	sim.cut.Store(true)
	for _, s := range []*Session{a, b} {
		select {
		case <-s.Done():
		case <-time.After(25 * time.Second):
			t.Fatal("session outlived its path")
		}
		if fail.CodeOf(s.Err()) != fail.DirectPathUnavailable {
			t.Errorf("Err = %v", s.Err())
		}
	}
	sim.cut.Store(false)
	a, b = connected(t, ca, cb, c1, c2)
	transfer(t, a, b, 1<<20)
}
