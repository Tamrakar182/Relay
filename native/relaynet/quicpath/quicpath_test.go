package quicpath

import (
	"context"
	"io"
	"net"
	"testing"
	"time"

	"github.com/quic-go/quic-go"

	"github.com/tamrakar/relay/native/relaynet/identity"
)

func udpPair(t testing.TB) (net.Conn, net.Conn) {
	lo := net.IPv4(127, 0, 0, 1)
	reserve := func() *net.UDPAddr {
		c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: lo})
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		return c.LocalAddr().(*net.UDPAddr)
	}
	la, lb := reserve(), reserve()
	a, err := net.DialUDP("udp4", la, lb)
	if err != nil {
		t.Fatal(err)
	}
	b, err := net.DialUDP("udp4", lb, la)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range []*net.UDPConn{a, b} {
		c.SetReadBuffer(4 << 20)
		c.SetWriteBuffer(4 << 20)
	}
	return a, b
}

func ids(t testing.TB) (a, b *identity.Identity) {
	var err error
	if a, err = identity.Generate(); err == nil {
		b, err = identity.Generate()
	}
	if err != nil {
		t.Fatal(err)
	}
	return
}

func TestCloseUnblocksReads(t *testing.T) {
	a, b := udpPair(t)
	defer b.Close()
	pc := NewPacketConn(a)
	done := make(chan error, 1)
	go func() { _, _, err := pc.ReadFrom(make([]byte, 10)); done <- err }()
	pc.SetReadDeadline(time.Now())
	select {
	case err := <-done:
		if ne, ok := err.(net.Error); !ok || !ne.Timeout() {
			t.Fatalf("got %v", err)
		}
	case <-time.After(time.Second):
		t.Fatal("deadline ignored")
	}
	pc.Close()
}

func TestGateDropsPackets(t *testing.T) {
	a, b := udpPair(t)
	defer a.Close()
	defer b.Close()
	pc := NewPacketConn(a)
	pc.SetOpen(false)
	if n, err := pc.WriteTo([]byte("no"), nil); n != 2 || err != nil {
		t.Fatal(n, err)
	}
	pc.SetOpen(true)
	pc.WriteTo([]byte("yes"), nil)
	buf := make([]byte, 8)
	b.SetReadDeadline(time.Now().Add(time.Second))
	if n, err := b.Read(buf); err != nil || string(buf[:n]) != "yes" || pc.Dropped() != 1 {
		t.Fatalf("%q %v dropped=%d", buf[:n], err, pc.Dropped())
	}
}

func bench(b *testing.B, client, server *quic.Conn) {
	const size = 50 << 20
	b.SetBytes(size)
	for b.Loop() {
		go func() {
			st, err := client.OpenUniStream()
			if err != nil {
				return
			}
			buf := make([]byte, 256<<10)
			for n := 0; n < size; n += len(buf) {
				st.Write(buf)
			}
			st.Close()
		}()
		st, err := server.AcceptUniStream(b.Context())
		if err != nil {
			b.Fatal(err)
		}
		if n, err := io.Copy(io.Discard, st); n != size || err != nil {
			b.Fatal(n, err)
		}
	}
	s := client.ConnectionStats()
	b.Logf("rtt %v sent %d lost %d", s.SmoothedRTT, s.PacketsSent, s.PacketsLost)
}

// The adapter over plain UDP, without ICE.
func BenchmarkAdapter(b *testing.B) {
	x, y := udpPair(b)
	i1, i2 := ids(b)
	sc := make(chan *Conn, 1)
	go func() { c, _ := Accept(context.Background(), NewPacketConn(y), i2, i1.ID()); sc <- c }()
	c, err := Dial(b.Context(), NewPacketConn(x), i1, i2.ID())
	if err != nil {
		b.Fatal(err)
	}
	s := <-sc
	bench(b, c.Conn, s.Conn)
	c.Close(0, "")
	s.Close(0, "")
}

// quic-go on its own socket: the best this machine does.
func BenchmarkPlainQUIC(b *testing.B) {
	i1, i2 := ids(b)
	for _, mtud := range []bool{false, true} {
		b.Run(map[bool]string{false: "1200", true: "mtud"}[mtud], func(b *testing.B) {
			cfg := config()
			cfg.DisablePathMTUDiscovery = !mtud
			ln, err := quic.ListenAddr("127.0.0.1:0", i2.TLS(i1.ID()), cfg)
			if err != nil {
				b.Fatal(err)
			}
			defer ln.Close()
			c, err := quic.DialAddr(b.Context(), ln.Addr().String(), i1.TLS(i2.ID()), cfg)
			if err != nil {
				b.Fatal(err)
			}
			s, err := ln.Accept(b.Context())
			if err != nil {
				b.Fatal(err)
			}
			bench(b, c, s)
			c.CloseWithError(0, "")
		})
	}
}
