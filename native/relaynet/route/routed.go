package route

import (
	"net"
	"net/netip"
	"sync"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

// checkEvery limits how long traffic could follow a route that has just changed,
// for example because a VPN began to carry everything.
const checkEvery = 250 * time.Millisecond

// routed guards a socket that the system wouldn't bind to its interface.
//
// Android does that under a VPN that apps may not bypass, even for addresses the
// VPN doesn't carry, which the system itself sends over Wi-Fi or mobile. Relay
// follows those routes and never overrides them. Before sending to an address it
// asks the system which local address it would use. If that isn't this socket's
// own, the VPN or another interface would carry the traffic, so it's refused.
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

// systemSource returns the local address that the system's routes give traffic
// to an address. Connecting a UDP socket sends nothing.
func systemSource(to netip.AddrPort) (netip.Addr, error) {
	c, err := net.DialUDP("udp", nil, net.UDPAddrFromAddrPort(to))
	if err != nil {
		return netip.Addr{}, err
	}
	defer c.Close()
	return c.LocalAddr().(*net.UDPAddr).AddrPort().Addr().Unmap(), nil
}
