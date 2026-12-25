package coordination

import (
	"fmt"
	"testing"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

func TestTLSChannel(t *testing.T) {
	var id [3]*identity.Identity
	for i := range id {
		id[i], _ = identity.Generate()
	}
	server, friend, stranger := id[0], id[1], id[2]
	l, err := Listen(server, "127.0.0.1:0", func(d identity.DeviceID) bool { return d == friend.ID() })
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	at := fmt.Sprintf("127.0.0.1:%d", l.Port())
	if _, err := Dial(t.Context(), friend, at, stranger.ID()); fail.CodeOf(err) != fail.AuthenticationFailed {
		t.Errorf("connected to the wrong server: %v", err)
	}
	// TLS 1.3: the stranger learns of the refusal on first read.
	if ch, err := Dial(t.Context(), stranger, at, server.ID()); err == nil {
		if _, err := ch.Recv(t.Context()); err == nil {
			t.Error("stranger was accepted")
		}
		ch.Close()
	}
	ch, err := Dial(t.Context(), friend, at, server.ID())
	if err != nil {
		t.Fatal(err)
	}
	defer ch.Close()
	got, err := l.Accept(t.Context())
	if err != nil || got.Peer != friend.ID() || got.Method() != "lan" {
		t.Fatalf("%+v %v", got, err)
	}
	defer got.Close()
	ch.Send(t.Context(), host())
	if s, err := got.Recv(t.Context()); err != nil || s != host() {
		t.Fatalf("%+v %v", s, err)
	}
	l.Close()
	time.Sleep(20 * time.Millisecond)
	if _, err := l.Accept(t.Context()); fail.CodeOf(err) != fail.Closed {
		t.Errorf("after close: %v", err)
	}
}
