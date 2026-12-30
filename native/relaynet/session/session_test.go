package session

import (
	"bytes"
	"context"
	"crypto/sha256"
	"fmt"
	"io"
	"math/rand/v2"
	"net"
	"net/netip"
	"runtime"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/icepath"
	"github.com/tamrakar/relay/native/relaynet/identity"
	"github.com/tamrakar/relay/native/relaynet/route"
)

func newID(t testing.TB) *identity.Identity {
	id, err := identity.Generate()
	if err != nil {
		t.Fatal(err)
	}
	return id
}

func pipe(t testing.TB) (coordination.Channel, coordination.Channel) {
	a, b := net.Pipe()
	ca, cb := coordination.OnConn(a, "test"), coordination.OnConn(b, "test")
	t.Cleanup(func() { ca.Close(); cb.Close() })
	return ca, cb
}

type states struct {
	mu   sync.Mutex
	list []State
	ch   chan State
}

func watcher() *states { return &states{ch: make(chan State, 64)} }

func (s *states) add(st State) {
	s.mu.Lock()
	s.list = append(s.list, st)
	s.mu.Unlock()
	s.ch <- st
}

func (s *states) wait(t testing.TB, want State, d time.Duration) {
	t.Helper()
	to := time.After(d)
	for {
		select {
		case st := <-s.ch:
			if st == want {
				return
			}
		case <-to:
			s.mu.Lock()
			defer s.mu.Unlock()
			t.Fatalf("no %q state within %v; saw %v", want, d, s.list)
		}
	}
}

func loopback() icepath.Config {
	return icepath.Config{STUN: []string{}, Policy: route.Policy{Loopback: true}}
}

type result struct {
	s   *Session
	err error
}

func connect(ctx context.Context, ca, cb coordination.Channel, a, b Config) (ra, rb result) {
	a.Initiator = true
	var wg sync.WaitGroup
	wg.Go(func() { ra.s, ra.err = Connect(ctx, a, ca) })
	wg.Go(func() { rb.s, rb.err = Connect(ctx, b, cb) })
	wg.Wait()
	return
}

func configs(t testing.TB, ic icepath.Config) (Config, Config) {
	a, b := newID(t), newID(t)
	return Config{Identity: a, Peer: b.ID(), ICE: ic}, Config{Identity: b, Peer: a.ID(), ICE: ic}
}

func connected(t testing.TB, ca, cb coordination.Channel, a, b Config) (*Session, *Session) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
	defer cancel()
	ra, rb := connect(ctx, ca, cb, a, b)
	if ra.err != nil || rb.err != nil {
		t.Fatalf("connect: %v / %v", ra.err, rb.err)
	}
	t.Cleanup(func() { ra.s.Close(); rb.s.Close() })
	return ra.s, rb.s
}

func transfer(t testing.TB, from, to *Session, size int64) time.Duration {
	t.Helper()
	src := func() io.Reader { return io.LimitReader(rand.NewChaCha8([32]byte{7}), size) }
	want := sha256.New()
	io.Copy(want, src())
	start := time.Now()
	errc := make(chan error, 1)
	go func() {
		st, err := from.OpenUniStreamSync(t.Context())
		if err == nil {
			_, err = io.CopyBuffer(struct{ io.Writer }{st}, src(), make([]byte, 256<<10))
			st.Close()
		}
		errc <- err
	}()
	rs, err := to.AcceptUniStream(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	got := sha256.New()
	n, err := io.Copy(got, rs)
	if err != nil || n != size {
		t.Fatalf("received %d of %d: %v", n, size, err)
	}
	if err := <-errc; err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got.Sum(nil), want.Sum(nil)) {
		t.Fatal("hash mismatch")
	}
	return time.Since(start)
}

func TestConnectAndTransfer(t *testing.T) {
	ca, cb := pipe(t)
	c1, c2 := configs(t, loopback())
	a, b := connected(t, ca, cb, c1, c2)
	if p := a.Path(); p.LocalType == "relay" || p.Interface == "" || p.Simulated {
		t.Errorf("path = %+v", p)
	}
	transfer(t, a, b, 20<<20)
	transfer(t, b, a, 20<<20)

	go func() {
		for {
			st, err := b.AcceptStream(context.Background())
			if err != nil {
				return
			}
			go func() { io.Copy(st, st); st.Close() }()
		}
	}()
	var wg sync.WaitGroup
	for i := range 64 {
		wg.Go(func() {
			st, err := a.OpenStreamSync(t.Context())
			if err != nil {
				t.Error(err)
				return
			}
			msg := bytes.Repeat([]byte{byte(i)}, 5000)
			st.Write(msg)
			st.Close()
			if got, err := io.ReadAll(st); err != nil || !bytes.Equal(got, msg) {
				t.Errorf("echo %d: %d bytes, %v", i, len(got), err)
			}
		})
	}
	wg.Wait()
	a.Close()
	select {
	case <-b.Done():
	case <-time.After(5 * time.Second):
		t.Fatal("peer didn't notice the close")
	}
	if fail.CodeOf(b.Err()) != fail.Closed {
		t.Errorf("Err = %v", b.Err())
	}
}

func TestPhysicalInterface(t *testing.T) {
	ic := icepath.Config{STUN: []string{}}
	if _, err := route.NewNet(ic.Policy); err != nil {
		t.Skip(err)
	}
	ca, cb := pipe(t)
	c1, c2 := configs(t, ic)
	a, b := connected(t, ca, cb, c1, c2)
	t.Logf("path %+v timing %+v", a.Path(), a.Timing())
	transfer(t, a, b, 5<<20)
}

func TestLostInterfaceEndsTheSession(t *testing.T) {
	for _, back := range []bool{false, true} {
		t.Run(fmt.Sprintf("comes back %v", back), func(t *testing.T) {
			t.Parallel()
			var gone atomic.Bool
			ic := loopback()
			system := func() []route.Interface {
				l, err := loopback().Policy.Eligible()
				if err != nil {
					t.Error(err)
				}
				return slices.DeleteFunc(l, func(i route.Interface) bool { return !i.Addrs[0].Addr().IsLoopback() })
			}()
			ic.Policy.Provider = func() ([]route.Interface, error) {
				if gone.Load() {
					return nil, nil
				}
				return system, nil
			}
			ca, cb := pipe(t)
			c1, c2 := configs(t, loopback())
			c1.ICE = ic
			a, _ := connected(t, ca, cb, c1, c2)
			gone.Store(true)
			start := time.Now()
			if back {
				time.AfterFunc(interfaceGrace/2, func() { gone.Store(false) })
			}
			select {
			case <-a.Done():
				if back || fail.CodeOf(a.Err()) != fail.DirectPathUnavailable {
					t.Fatalf("ended after %v: %v", time.Since(start), a.Err())
				}
			case <-time.After(interfaceGrace + 2*time.Second):
				if !back {
					t.Fatal("session outlived its interface")
				}
			}
		})
	}
}

func TestWrongIdentity(t *testing.T) {
	for _, who := range []string{"server is an impostor", "client is an impostor"} {
		t.Run(who, func(t *testing.T) {
			t.Parallel()
			ca, cb := pipe(t)
			c1, c2 := configs(t, loopback())
			if strings.HasPrefix(who, "server") {
				c2.Identity = newID(t)
			} else {
				c1.Identity = newID(t)
			}
			ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
			defer cancel()
			ra, rb := connect(ctx, ca, cb, c1, c2)
			if ra.err == nil || rb.err == nil {
				t.Fatalf("connected to the wrong device: %v / %v", ra.err, rb.err)
			}
			if fail.CodeOf(ra.err) != fail.AuthenticationFailed && fail.CodeOf(rb.err) != fail.AuthenticationFailed {
				t.Errorf("codes: %v / %v", ra.err, rb.err)
			}
		})
	}
}

func TestResponderLearnsPeer(t *testing.T) {
	ca, cb := pipe(t)
	c1, c2 := configs(t, loopback())
	c2.Peer = ""
	_, b := connected(t, ca, cb, c1, c2)
	if b.Peer() != c1.Identity.ID() {
		t.Fatalf("peer = %q", b.Peer())
	}
}

func TestCancelAndLeaks(t *testing.T) {
	before := runtime.NumGoroutine()
	for range 5 {
		x, y := net.Pipe()
		ca, cb := coordination.OnConn(x, "test"), coordination.OnConn(y, "test")
		c1, _ := configs(t, loopback())
		c1.Initiator = true
		ctx, cancel := context.WithCancel(t.Context())
		time.AfterFunc(20*time.Millisecond, cancel)
		start := time.Now()
		if _, err := Connect(ctx, c1, ca); fail.CodeOf(err) != fail.Cancelled {
			t.Fatalf("got %v", err)
		}
		if d := time.Since(start); d > 3*time.Second {
			t.Errorf("cancel took %v", d)
		}
		ca.Close()
		cb.Close()

		x, y = net.Pipe()
		ca, cb = coordination.OnConn(x, "test"), coordination.OnConn(y, "test")
		c1, c2 := configs(t, loopback())
		ra, rb := connect(t.Context(), ca, cb, c1, c2)
		if ra.err != nil || rb.err != nil {
			t.Fatal(ra.err, rb.err)
		}
		ra.s.Close()
		rb.s.Close()
		ca.Close()
		cb.Close()
	}
	deadline := time.Now().Add(8 * time.Second)
	for runtime.NumGoroutine() > before+3 && time.Now().Before(deadline) {
		time.Sleep(50 * time.Millisecond)
	}
	if n := runtime.NumGoroutine(); n > before+3 {
		buf := make([]byte, 1<<20)
		t.Fatalf("goroutines %d -> %d\n%s", before, n, buf[:runtime.Stack(buf, true)])
	}
}

func BenchmarkThroughput(b *testing.B) {
	ca, cb := pipe(b)
	c1, c2 := configs(b, loopback())
	x, y := connected(b, ca, cb, c1, c2)
	const size = 50 << 20
	b.SetBytes(size)
	for b.Loop() {
		transfer(b, x, y, size)
	}
	st := x.ConnectionStats()
	b.Logf("rtt %v, packets sent %d, lost %d", st.SmoothedRTT, st.PacketsSent, st.PacketsLost)
}

func TestDeniedSocketsFailAtOnce(t *testing.T) {
	a, b := newID(t), newID(t)
	ca, cb := pipe(t)
	denied := loopback()
	denied.Policy.Provider = func() ([]route.Interface, error) {
		return []route.Interface{{Name: "nope0", Index: 99999, MTU: 1500, Addrs: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/8")}}}, nil
	}
	start := time.Now()
	ra, rb := connect(t.Context(), ca, cb, Config{Identity: a, Peer: b.ID(), ICE: loopback()}, Config{Identity: b, Peer: a.ID(), ICE: denied})
	for _, r := range []result{ra, rb} {
		if fail.CodeOf(r.err) != fail.DisallowedPath {
			t.Errorf("got %v", r.err)
		}
	}
	if d := time.Since(start); d > 2*time.Second {
		t.Errorf("took %v", d)
	}
}
