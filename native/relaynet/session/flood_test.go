package session

import (
	"io"
	"sync/atomic"
	"testing"
	"time"
)

func TestStreamsMoveDuringADatagramFlood(t *testing.T) {
	a, b := loopbackPair(t)
	stop := make(chan struct{})
	defer close(stop)
	go func() {
		body := make([]byte, 1100)
		for {
			select {
			case <-stop:
				return
			default:
				if ok, _ := a.SendDatagram(body); !ok {
					time.Sleep(20 * time.Microsecond)
				}
			}
		}
	}()
	var got atomic.Int64
	go func() {
		for {
			if _, err := b.ReceiveDatagram(t.Context()); err != nil {
				return
			}
			got.Add(1)
		}
	}()
	time.Sleep(200 * time.Millisecond)
	start := time.Now()
	st, err := a.OpenUniStreamSync(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		st.Write(make([]byte, 4<<20))
		st.Close()
	}()
	r, err := b.AcceptUniStream(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	r.SetReadDeadline(time.Now().Add(5 * time.Second))
	n, err := io.Copy(io.Discard, r)
	t.Logf("4 MiB beside a flood took %v, %d datagrams received", time.Since(start), got.Load())
	if err != nil || n != 4<<20 {
		t.Fatal(n, err)
	}
}
