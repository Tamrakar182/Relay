package route

import (
	"net"
	"net/netip"
	"sync"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

const checkEvery = 250 * time.Millisecond

type routed struct {
	local  netip.Addr
	source func(netip.AddrPort) (netip.Addr, error)
	onDeny func()

	mu    sync.Mutex
	known map[netip.Addr]verdict
}

type verdict struct {
	ok    bool
	until time.Time
}

func (r *routed) check(to netip.AddrPort) error {
	ip := to.Addr().Unmap()
	now := time.Now()
	r.mu.Lock()
	defer r.mu.Unlock()
	v, found := r.known[ip]
	if !found || now.After(v.until) {
		src, err := r.source(netip.AddrPortFrom(ip, to.Port()))
		v = verdict{ok: err == nil && src.WithZone("") == r.local, until: now.Add(checkEvery)}
		if len(r.known) >= 256 {
			clear(r.known)
		}
		r.known[ip] = v
		if !v.ok {
			r.onDeny()
		}
	}
	if !v.ok {
		return fail.New(fail.DisallowedPath, "the system routes this address elsewhere")
	}
	return nil
}

func systemSource(to netip.AddrPort) (netip.Addr, error) {
	c, err := net.DialUDP("udp", nil, net.UDPAddrFromAddrPort(to))
	if err != nil {
		return netip.Addr{}, err
	}
	defer c.Close()
	return c.LocalAddr().(*net.UDPAddr).AddrPort().Addr().Unmap(), nil
}
