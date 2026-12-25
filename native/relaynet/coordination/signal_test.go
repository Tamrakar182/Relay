package coordination

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"net"
	"strings"
	"testing"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

const sid = "0123456789abcdef0123456789abcdef"

func host() Signal {
	return Signal{Version: 1, Session: sid, Type: Candidate, Candidate: "1 1 udp 2130706431 192.168.1.2 5000 typ host"}
}

func TestValidate(t *testing.T) {
	if err := host().Validate(); err != nil {
		t.Fatal(err)
	}
	relay := host()
	relay.Candidate = "1 1 udp 1 203.0.113.1 5000 typ relay raddr 192.168.1.2 rport 5000"
	if err := relay.Validate(); fail.CodeOf(err) != fail.DisallowedPath {
		t.Errorf("relay candidate: %v", err)
	}
	tcp := host()
	tcp.Candidate = "1 1 tcp 1 192.168.1.2 5000 typ host tcptype passive"
	short := Signal{Version: 1, Session: sid, Type: Offer, Ufrag: "abcd", Pwd: "short"}
	anonymous := Signal{Version: 1, Session: sid, Type: Offer, Ufrag: "abcd", Pwd: strings.Repeat("x", 22)}
	unknown := Signal{Version: 1, Session: sid, Type: "data"}
	smuggled := Signal{Version: 1, Session: sid, Type: Cancel, Candidate: "payload"}
	version := host()
	version.Version = 2
	for _, s := range []Signal{tcp, short, anonymous, unknown, smuggled, version, {}} {
		if s.Validate() == nil {
			t.Errorf("accepted %+v", s)
		}
	}
}

func pair(t *testing.T) (Channel, Channel) {
	a, b := net.Pipe()
	ca, cb := OnConn(a, "test"), OnConn(b, "test")
	t.Cleanup(func() { ca.Close(); cb.Close() })
	return ca, cb
}

func TestRecvCancelLosesNothing(t *testing.T) {
	a, b := pair(t)
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Millisecond)
	defer cancel()
	if _, err := b.Recv(ctx); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	if err := a.Send(t.Context(), host()); err != nil {
		t.Fatal(err)
	}
	if s, err := b.Recv(t.Context()); err != nil || s != host() {
		t.Fatalf("%+v %v", s, err)
	}
}

func TestByteBudget(t *testing.T) {
	a, b := pair(t)
	go func() {
		for {
			if _, err := b.Recv(context.Background()); err != nil {
				return
			}
		}
	}()
	sent := 0
	for {
		if err := a.Send(t.Context(), host()); err != nil {
			if fail.CodeOf(err) != fail.CoordinationFailed {
				t.Fatal(err)
			}
			break
		}
		if sent++; sent > MaxChannelBytes {
			t.Fatal("no budget")
		}
	}
	if sent < 100 {
		t.Fatalf("budget hit after only %d signals", sent)
	}
}

func FuzzReadFrame(f *testing.F) {
	frame := func(s string) []byte {
		return append(binary.BigEndian.AppendUint16(nil, uint16(len(s))), s...)
	}
	f.Add(frame(`{"v":1,"s":"` + sid + `","t":"candidate","c":"1 1 udp 1 192.168.1.2 5 typ host"}`))
	f.Add(frame(`{"v":1,"s":"` + sid + `","t":"offer","u":"abcd","p":"` + strings.Repeat("x", 22) + `"}`))
	f.Add(frame(`{"v":1,"s":"` + sid + `","t":"offer","d":"` + strings.Repeat("a", 52) + `","u":"abcd","p":"` + strings.Repeat("x", 22) + `"}`))
	f.Add([]byte{0xff, 0xff, 0})
	f.Fuzz(func(t *testing.T, b []byte) {
		s, n, err := readFrame(bytes.NewReader(b))
		if n > MaxFrame+2 {
			t.Fatalf("read %d bytes", n)
		}
		if err == nil && s.Validate() != nil {
			t.Fatal("returned an invalid signal")
		}
	})
}
