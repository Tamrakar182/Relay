package session

import (
	"bytes"
	"context"
	"testing"
	"time"

	"github.com/pion/ice/v4"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

func loopbackPair(t *testing.T) (*Session, *Session) {
	ca, cb := pipe(t)
	a, b := configs(t, loopback())
	return connected(t, ca, cb, a, b)
}

func send(t *testing.T, s *Session, b []byte) {
	t.Helper()
	if sent, err := s.SendDatagram(b); !sent || err != nil {
		t.Fatalf("sent %v: %v", sent, err)
	}
}

func receive(t *testing.T, s *Session) []byte {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	b, err := s.ReceiveDatagram(ctx)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestDatagramsBothWays(t *testing.T) {
	a, b := loopbackPair(t)
	for _, size := range []int{1, 700, MaxDatagram} {
		want := bytes.Repeat([]byte{byte(size)}, size)
		send(t, a, want)
		if got := receive(t, b); !bytes.Equal(got, want) {
			t.Fatalf("got %d bytes, want %d", len(got), size)
		}
		send(t, b, want)
		if got := receive(t, a); !bytes.Equal(got, want) {
			t.Fatalf("got %d bytes back, want %d", len(got), size)
		}
	}
}

func TestDatagramTooLarge(t *testing.T) {
	a, _ := loopbackPair(t)
	if sent, err := a.SendDatagram(make([]byte, MaxDatagram+1)); sent || fail.CodeOf(err) != fail.InvalidArgument {
		t.Fatalf("sent %v: %v", sent, err)
	}
}

func TestDatagramsDroppedWhilePausedAndRefusedAfterEnd(t *testing.T) {
	a, b := loopbackPair(t)
	a.iceState(ice.ConnectionStateDisconnected)
	if sent, err := a.SendDatagram([]byte("lost")); sent || err != nil {
		t.Fatalf("while paused: sent %v: %v", sent, err)
	}
	a.iceState(ice.ConnectionStateConnected)
	send(t, a, []byte("kept"))
	if got := receive(t, b); string(got) != "kept" {
		t.Fatalf("got %q", got)
	}
	a.Close()
	if sent, err := a.SendDatagram([]byte("late")); sent || fail.CodeOf(err) != fail.Closed {
		t.Fatalf("after closing: sent %v: %v", sent, err)
	}
}

func TestDatagramSendNeverBlocks(t *testing.T) {
	a, b := loopbackPair(t)
	received := make(chan int, 1)
	go func() {
		n := 0
		for {
			ctx, cancel := context.WithTimeout(t.Context(), time.Second)
			_, err := b.ReceiveDatagram(ctx)
			cancel()
			if err != nil {
				received <- n
				return
			}
			n++
		}
	}()
	sent, dropped := 0, 0
	var worst time.Duration
	body := make([]byte, 1000)
	for range 50_000 {
		start := time.Now()
		ok, err := a.SendDatagram(body)
		worst = max(worst, time.Since(start))
		if err != nil {
			t.Fatal(err)
		}
		if ok {
			sent++
		} else {
			dropped++
		}
	}
	got := <-received
	t.Logf("sent %d, dropped %d, received %d, worst call %v", sent, dropped, got, worst)
	if dropped == 0 || got == 0 || got > sent || worst > 500*time.Millisecond {
		t.Fatal("a flood should drop datagrams without waiting")
	}
}

func TestUrgentStreamGoesFirst(t *testing.T) {
	a, b := loopbackPair(t)
	const size = 40 << 20
	ctx := t.Context()
	block := make([]byte, 64<<10)
	open := func(tag byte, urgency int8) {
		st, err := a.OpenUniStreamSync(ctx)
		if err != nil {
			t.Fatal(err)
		}
		st.SetPriority(urgency, true)
		if _, err := st.Write([]byte{tag}); err != nil {
			t.Fatal(err)
		}
		go func() {
			for n := 0; n < size; n += len(block) {
				if _, err := st.Write(block); err != nil {
					return
				}
			}
			st.Close()
		}()
	}
	open('l', 5)
	open('h', 1)
	type event struct {
		tag  byte
		n    int
		done bool
	}
	events := make(chan event, 1024)
	for range 2 {
		st, err := b.AcceptUniStream(ctx)
		if err != nil {
			t.Fatal(err)
		}
		go func() {
			tag := make([]byte, 1)
			if _, err := st.Read(tag); err != nil {
				return
			}
			buf := make([]byte, 64<<10)
			for {
				n, err := st.Read(buf)
				events <- event{tag[0], n, err != nil}
				if err != nil {
					return
				}
			}
		}()
	}
	got := map[byte]int{}
	for {
		select {
		case e := <-events:
			got[e.tag] += e.n
			if e.tag == 'h' && e.done {
				t.Logf("urgent stream finished %d MiB while the other received %d KiB", got['h']>>20, got['l']>>10)
				if got['l'] > size/3 {
					t.Fatal("the urgent stream didn't go first")
				}
				for !e.done || e.tag != 'l' {
					e = <-events
					got[e.tag] += e.n
				}
				if got['l'] < size {
					t.Fatalf("the other stream stopped at %d", got['l'])
				}
				return
			}
			if e.tag == 'l' && e.done {
				t.Fatal("the other stream finished first")
			}
		case <-time.After(30 * time.Second):
			t.Fatal("stalled")
		}
	}
}
