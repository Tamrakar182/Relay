package tailcatlink

import (
	"context"
	"os"
	"testing"
	"time"

	"github.com/tamrakar/relay/native/relaynet/coordination"
)

// Uses Tailscale's public relays, so it only runs on request. It carries one
// signal each way and no user data.
func TestPublicRelay(t *testing.T) {
	if os.Getenv("RELAY_LIVE_TESTS") == "" {
		t.Skip("set RELAY_LIVE_TESTS=1")
	}
	ctx, cancel := context.WithTimeout(t.Context(), 50*time.Second)
	defer cancel()
	l, err := Listen(ctx, Config{})
	if err != nil {
		t.Fatal(err)
	}
	addr := l.Address()
	saved, err := l.Save()
	if err != nil {
		t.Fatal(err)
	}
	l.Close()
	l, err = Listen(ctx, Config{NodeKey: saved.NodeKey, PSK: saved.PSK, Region: saved.Region})
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	if l.Address() != addr {
		t.Fatal("the address changed after a restart")
	}
	got := make(chan coordination.Signal, 1)
	go func() {
		ch, err := l.Accept()
		if err != nil {
			return
		}
		if s, err := ch.Recv(ctx); err == nil {
			got <- s
		}
	}()
	start := time.Now()
	ch, err := Dial(ctx, addr, "")
	if err != nil {
		t.Fatal(err)
	}
	defer ch.Close()
	want := coordination.Signal{Version: 1, Session: "0123456789abcdef0123456789abcdef", Type: coordination.Cancel}
	if err := ch.Send(ctx, want); err != nil {
		t.Fatal(err)
	}
	select {
	case s := <-got:
		if s != want {
			t.Fatalf("%+v", s)
		}
		t.Logf("dial and first signal took %v", time.Since(start))
	case <-ctx.Done():
		t.Fatal("no signal")
	}
}
