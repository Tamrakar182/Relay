// Package quicpath runs QUIC over an established ICE path.
package quicpath

import (
	"context"
	"net"
	"os"
	"sync/atomic"
	"time"

	"github.com/quic-go/quic-go"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

// PacketSize is the QUIC packet size. Through the adapter quic-go can't set the
// Don't Fragment bit, so it doesn't probe for a larger MTU. 1200 is the QUIC
// minimum and fits every path that can carry QUIC at all.
const PacketSize = 1200

// addr stands for "the ICE-selected path". QUIC sees one constant address; ICE
// owns the real ones, so quic-go never migrates on its own.
type addr string

func (addr) Network() string  { return "ice" }
func (a addr) String() string { return string(a) }

// PacketConn adapts ICE's connected, packet-preserving net.Conn to the
// net.PacketConn quic-go wants. While the gate is closed, outgoing packets are
// dropped, which QUIC treats as loss.
type PacketConn struct {
	conn    net.Conn
	open    atomic.Bool
	dropped atomic.Uint64
}

func NewPacketConn(c net.Conn) *PacketConn {
	p := &PacketConn{conn: c}
	p.open.Store(true)
	return p
}

// SetOpen opens or closes the gate.
func (p *PacketConn) SetOpen(v bool) { p.open.Store(v) }

// Dropped counts packets withheld by the gate.
func (p *PacketConn) Dropped() uint64 { return p.dropped.Load() }

func (p *PacketConn) ReadFrom(b []byte) (int, net.Addr, error) {
	n, err := p.conn.Read(b)
	return n, addr("peer"), err
}

func (p *PacketConn) WriteTo(b []byte, _ net.Addr) (int, error) {
	if !p.open.Load() {
		p.dropped.Add(1)
		return len(b), nil
	}
	return p.conn.Write(b)
}

func (p *PacketConn) Close() error                       { return p.conn.Close() }
func (p *PacketConn) LocalAddr() net.Addr                { return addr("self") }
func (p *PacketConn) SetDeadline(t time.Time) error      { return p.conn.SetDeadline(t) }
func (p *PacketConn) SetReadDeadline(t time.Time) error  { return p.conn.SetReadDeadline(t) }
func (p *PacketConn) SetWriteDeadline(t time.Time) error { return p.conn.SetWriteDeadline(t) }

func init() {
	// The adapter has no socket to size: route.Net sizes the real ones.
	os.Setenv("QUIC_GO_DISABLE_RECEIVE_BUFFER_WARNING", "true")
}

func config() *quic.Config {
	return &quic.Config{
		HandshakeIdleTimeout:           10 * time.Second,
		MaxIdleTimeout:                 20 * time.Second,
		KeepAlivePeriod:                5 * time.Second,
		InitialPacketSize:              PacketSize,
		DisablePathMTUDiscovery:        true,
		MaxIncomingStreams:             256,
		MaxIncomingUniStreams:          256,
		InitialStreamReceiveWindow:     1 << 20,
		MaxStreamReceiveWindow:         8 << 20,
		InitialConnectionReceiveWindow: 2 << 20,
		MaxConnectionReceiveWindow:     16 << 20,
		EnableDatagrams:                true,
	}
}

// Conn is an authenticated QUIC connection and the transport under it.
type Conn struct {
	*quic.Conn
	tr *quic.Transport
	pc *PacketConn
}

// Close ends the connection, the transport and the ICE path.
func (c *Conn) Close(code uint64, reason string) error {
	err := c.Conn.CloseWithError(quic.ApplicationErrorCode(code), reason)
	c.tr.Close()
	c.pc.Close()
	return err
}

// Dial connects as the QUIC client. It takes ownership of pc.
func Dial(ctx context.Context, pc *PacketConn, id *identity.Identity, peer identity.DeviceID) (*Conn, error) {
	tr := &quic.Transport{Conn: pc}
	qc, err := tr.Dial(ctx, addr("peer"), id.TLS(peer), config())
	if err != nil {
		tr.Close()
		pc.Close()
		return nil, classify(ctx, err)
	}
	return &Conn{Conn: qc, tr: tr, pc: pc}, nil
}

// Accept waits for the peer's connection as the QUIC server. It takes
// ownership of pc.
func Accept(ctx context.Context, pc *PacketConn, id *identity.Identity, peer identity.DeviceID) (*Conn, error) {
	tr := &quic.Transport{Conn: pc}
	ln, err := tr.Listen(id.TLS(peer), config())
	if err == nil {
		var qc *quic.Conn
		if qc, err = ln.Accept(ctx); err == nil {
			// One connection per path: stop accepting. Accepted
			// connections keep working.
			ln.Close()
			return &Conn{Conn: qc, tr: tr, pc: pc}, nil
		}
	}
	tr.Close()
	pc.Close()
	return nil, classify(ctx, err)
}

func classify(ctx context.Context, err error) error {
	if ctx.Err() != nil {
		return fail.Wrap(fail.CodeOf(ctx.Err()), "QUIC handshake", ctx.Err())
	}
	return fail.Wrap(fail.QUICHandshakeFailed, "QUIC handshake", err)
}
