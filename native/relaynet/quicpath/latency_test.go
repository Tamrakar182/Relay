package quicpath

import (
	"context"
	"fmt"
	"io"
	"net"
	"os"
	"testing"
	"time"
)

type timed struct {
	b  []byte
	at time.Time
}

// delayed is an in-memory lossless packet link with a fixed one-way delay.
type delayed struct {
	in, out chan timed
	delay   time.Duration
	done    chan struct{}
	dl      chan struct{}
}

func (d *delayed) Read(b []byte) (int, error) {
	select {
	case p := <-d.in:
		time.Sleep(time.Until(p.at))
		return copy(b, p.b), nil
	case <-d.dl:
		return 0, os.ErrDeadlineExceeded
	case <-d.done:
		return 0, io.EOF
	}
}
func (d *delayed) Write(b []byte) (int, error) {
	select {
	case d.out <- timed{append([]byte(nil), b...), time.Now().Add(d.delay)}:
	default: // queue overflow is loss
	}
	return len(b), nil
}
func (d *delayed) Close() error                     { return nil }
func (d *delayed) LocalAddr() net.Addr              { return addr("x") }
func (d *delayed) RemoteAddr() net.Addr             { return addr("y") }
func (d *delayed) SetDeadline(time.Time) error      { return nil }
func (d *delayed) SetWriteDeadline(time.Time) error { return nil }
func (d *delayed) SetReadDeadline(t time.Time) error {
	if !t.IsZero() {
		select {
		case d.dl <- struct{}{}:
		default:
		}
	}
	return nil
}

func BenchmarkLatency(b *testing.B) {
	for _, rtt := range []time.Duration{4 * time.Millisecond, 40 * time.Millisecond} {
		b.Run(fmt.Sprint(rtt), func(b *testing.B) {
			p, q := make(chan timed, 1<<15), make(chan timed, 1<<15)
			done := make(chan struct{})
			x := &delayed{p, q, rtt / 2, done, make(chan struct{}, 1)}
			y := &delayed{q, p, rtt / 2, done, make(chan struct{}, 1)}
			i1, i2 := ids(b)
			sc := make(chan *Conn, 1)
			go func() { c, _ := Accept(context.Background(), NewPacketConn(y), i2, i1.ID()); sc <- c }()
			c, err := Dial(b.Context(), NewPacketConn(x), i1, i2.ID())
			if err != nil {
				b.Fatal(err)
			}
			s := <-sc
			bench(b, c.Conn, s.Conn)
			c.CloseWithError(0, "")
			s.CloseWithError(0, "")
			close(done)
		})
	}
}
