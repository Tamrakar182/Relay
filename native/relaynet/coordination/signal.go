// Package coordination carries ICE signaling between paired devices.
//
// The Channel API accepts typed Signals only, and each frame and the channel
// as a whole have small byte budgets. There is no way to pass payload bytes, so
// a coordination link that happens to be relayed can't carry user data.
package coordination

import (
	"bufio"
	"context"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"sync"

	"github.com/pion/ice/v4"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

const (
	Version = 1
	// MaxFrame bounds one encoded signal.
	MaxFrame = 2 << 10
	// MaxChannelBytes bounds everything sent, and received, on one channel.
	MaxChannelBytes = 256 << 10
)

type Type string

const (
	Offer           Type = "offer"
	Answer          Type = "answer"
	Candidate       Type = "candidate"
	EndOfCandidates Type = "end_of_candidates"
	Cancel          Type = "cancel"
	Failed          Type = "failed"
)

// Signal is one signaling message.
type Signal struct {
	Version   int    `json:"v"`
	Session   string `json:"s"`
	Type      Type   `json:"t"`
	Ufrag     string `json:"u,omitempty"`
	Pwd       string `json:"p,omitempty"`
	Candidate string `json:"c,omitempty"`
	Code      int    `json:"e,omitempty"`
	// Device is the offering device's claimed ID. It says whom to expect; the
	// QUIC handshake then proves it.
	Device string `json:"d,omitempty"`
}

// Validate rejects malformed signals and relay candidates.
func (s Signal) Validate() error {
	if s.Version != Version {
		return fail.New(fail.ProtocolIncompatible, "unsupported signaling version")
	}
	bad := func(m string) error { return fail.New(fail.CoordinationFailed, m) }
	if len(s.Session) != 32 {
		return bad("bad session ID")
	}
	if s.Type == Offer {
		if _, err := identity.ParseID(s.Device); err != nil {
			return bad("offer without a device ID")
		}
	} else if s.Device != "" {
		return bad("unexpected device ID")
	}
	hasCreds := s.Ufrag != "" || s.Pwd != ""
	switch s.Type {
	case Offer, Answer:
		// RFC 8445 sizes.
		if len(s.Ufrag) < 4 || len(s.Ufrag) > 256 || len(s.Pwd) < 22 || len(s.Pwd) > 256 || s.Candidate != "" {
			return bad("bad ICE credentials")
		}
	case Candidate:
		if hasCreds {
			return bad("unexpected credentials")
		}
		c, err := ice.UnmarshalCandidate(s.Candidate)
		if err != nil {
			return bad("malformed candidate")
		}
		if c.Type() == ice.CandidateTypeRelay {
			return fail.New(fail.DisallowedPath, "relay candidate refused")
		}
		if !c.NetworkType().IsUDP() {
			return bad("candidate is not UDP")
		}
	case EndOfCandidates, Cancel, Failed:
		if hasCreds || s.Candidate != "" {
			return bad("unexpected fields")
		}
	default:
		return bad("unknown signal type")
	}
	return nil
}

// Channel exchanges signals with one peer. Recv may be cancelled without
// losing messages.
type Channel interface {
	Send(ctx context.Context, s Signal) error
	Recv(ctx context.Context) (Signal, error)
	// Method names the coordination method, such as "lan" or "tailcat".
	Method() string
	Close() error
}

type connChannel struct {
	conn   net.Conn
	method string
	in     chan Signal
	done   chan struct{}
	once   sync.Once

	wmu  sync.Mutex
	sent int

	emu sync.Mutex
	err error
}

// OnConn runs the signaling framing over a stream connection, which it owns.
func OnConn(c net.Conn, method string) Channel {
	ch := &connChannel{conn: c, method: method, in: make(chan Signal, 16), done: make(chan struct{})}
	go ch.readLoop()
	return ch
}

func (c *connChannel) Method() string { return c.method }

func (c *connChannel) setErr(err error) {
	c.emu.Lock()
	if c.err == nil {
		c.err = err
	}
	c.emu.Unlock()
}

func (c *connChannel) lastErr() error {
	c.emu.Lock()
	defer c.emu.Unlock()
	return c.err
}

func (c *connChannel) readLoop() {
	defer close(c.in)
	r := bufio.NewReaderSize(c.conn, MaxFrame+2)
	total := 0
	for {
		s, n, err := readFrame(r)
		total += n
		if err == nil && total > MaxChannelBytes {
			err = fail.New(fail.CoordinationFailed, "signaling byte budget exceeded")
		}
		if err != nil {
			c.setErr(fail.Wrap(fail.CoordinationFailed, "coordination link closed", err))
			c.conn.Close()
			return
		}
		select {
		case c.in <- s:
		case <-c.done:
			return
		}
	}
}

func readFrame(r io.Reader) (Signal, int, error) {
	var h [2]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return Signal{}, 0, err
	}
	n := int(binary.BigEndian.Uint16(h[:]))
	if n == 0 || n > MaxFrame {
		return Signal{}, 2, fail.New(fail.CoordinationFailed, "bad signaling frame size")
	}
	b := make([]byte, n)
	if _, err := io.ReadFull(r, b); err != nil {
		return Signal{}, 2, err
	}
	var s Signal
	if err := json.Unmarshal(b, &s); err != nil {
		return Signal{}, n + 2, fail.New(fail.CoordinationFailed, "malformed signaling frame")
	}
	return s, n + 2, s.Validate()
}

func (c *connChannel) Send(ctx context.Context, s Signal) error {
	s.Version = Version
	if err := s.Validate(); err != nil {
		return err
	}
	b, err := json.Marshal(s)
	if err != nil {
		return err
	}
	if len(b) > MaxFrame {
		return fail.New(fail.CoordinationFailed, "signal too large")
	}
	c.wmu.Lock()
	defer c.wmu.Unlock()
	if c.sent+len(b)+2 > MaxChannelBytes {
		return fail.New(fail.CoordinationFailed, "signaling byte budget exceeded")
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	// A cancelled write may leave a partial frame, so it ends the channel.
	stop := context.AfterFunc(ctx, func() { c.Close() })
	defer stop()
	frame := binary.BigEndian.AppendUint16(make([]byte, 0, len(b)+2), uint16(len(b)))
	n, err := c.conn.Write(append(frame, b...))
	c.sent += n
	if err != nil {
		return fail.Wrap(fail.CoordinationFailed, "sending signal", err)
	}
	return nil
}

func (c *connChannel) Recv(ctx context.Context) (Signal, error) {
	select {
	case s, ok := <-c.in:
		if !ok {
			if err := c.lastErr(); err != nil {
				return Signal{}, err
			}
			return Signal{}, fail.New(fail.Closed, "coordination channel closed")
		}
		return s, nil
	case <-ctx.Done():
		return Signal{}, ctx.Err()
	}
}

func (c *connChannel) Close() error {
	c.once.Do(func() { close(c.done) })
	return c.conn.Close()
}
