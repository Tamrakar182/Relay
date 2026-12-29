package session

import (
	"bytes"
	"context"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

const (
	MaxDatagram   = 1150
	datagramQueue = 32
	datagramBatch = 16
	streamShare   = 3
	shortestPause = 50 * time.Microsecond
	longestPause  = 2 * time.Millisecond
)

func (s *Session) SendDatagram(b []byte) (bool, error) {
	if len(b) > MaxDatagram {
		return false, fail.New(fail.InvalidArgument, "datagram too large")
	}
	s.mu.Lock()
	state := s.state
	s.mu.Unlock()
	switch state {
	case Connected:
	case Ended:
		return false, fail.New(fail.Closed, "connection ended")
	default:
		return false, nil
	}
	select {
	case s.datagrams <- bytes.Clone(b):
		return true, nil
	default:
		return false, nil
	}
}

func (s *Session) ReceiveDatagram(ctx context.Context) ([]byte, error) {
	return s.Conn.ReceiveDatagram(ctx)
}

func (s *Session) sendDatagrams() {
	for {
		select {
		case b := <-s.datagrams:
			start := time.Now()
			if !s.sendBatch(b) {
				return
			}
			if !s.pause(time.Since(start) / streamShare) {
				return
			}
		case <-s.ended:
			return
		}
	}
}

func (s *Session) sendBatch(b []byte) bool {
	target := s.ConnectionStats().BytesSent
	for n := 1; ; n++ {
		if s.Conn.SendDatagram(b) == nil {
			target += uint64(len(b))
		}
		if n == datagramBatch {
			break
		}
		select {
		case b = <-s.datagrams:
			continue
		default:
		}
		break
	}
	for wait := shortestPause; s.ConnectionStats().BytesSent < target; wait = min(2*wait, longestPause) {
		if !s.pause(wait) {
			return false
		}
	}
	return true
}

func (s *Session) pause(d time.Duration) bool {
	select {
	case <-time.After(d):
		return true
	case <-s.ended:
		return false
	}
}
