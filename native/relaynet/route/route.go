// Package route makes sure payload sockets use physical interfaces only.
//
// Rejecting ICE relay candidates is not enough: a host candidate on a VPN
// interface, or an unbound socket following a VPN default route, can still be
// carried by a relay underneath. So every socket handed to ICE is created
// here, bound to an approved interface. Where Android forbids binding, each
// destination's route is checked instead: see routed.
package route

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"syscall"

	"github.com/pion/transport/v5"
	"github.com/pion/transport/v5/stdnet"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

// Interface describes a network interface that payload may use.
type Interface struct {
	Name  string
	Index int
	MTU   int
	Addrs []netip.Prefix
	// NetworkHandle is Android's Network.getNetworkHandle(); 0 elsewhere.
	NetworkHandle int64
}

// Provider lists candidate interfaces. Android supplies its own, because apps
// can't enumerate interfaces there.
type Provider func() ([]Interface, error)

// Policy decides which interfaces are eligible.
type Policy struct {
	// Provider defaults to the operating system's interface list.
	Provider Provider
	// Loopback also admits the loopback interface. For tests.
	Loopback bool
}

// physicalPrefixes is an allowlist, so an unknown interface is refused.
var physicalPrefixes = map[string][]string{
	"darwin": {"en"},
	"linux":  {"en", "eth", "wl"},
}

// tunnelPrefixes are refused on Android. Vendors name mobile interfaces as they
// like, so there the Provider must leave out what the system calls a VPN, and
// this only guards against mistakes.
var tunnelPrefixes = []string{"tun", "tap", "wg", "ppp", "ipsec", "tailscale", "utun", "dummy"}

// tailscaleULA is Tailscale's and Tailcat's IPv6 range. Their IPv4 range,
// 100.64.0.0/10, is also what mobile carriers use, so it can't be refused by
// address: the interface allowlist covers it.
var tailscaleULA = netip.MustParsePrefix("fd7a:115c:a1e0::/48")

func isPhysicalName(goos, name string) bool {
	if goos == "android" {
		for _, p := range tunnelPrefixes {
			if strings.HasPrefix(name, p) {
				return false
			}
		}
		return name != ""
	}
	for _, p := range physicalPrefixes[goos] {
		if strings.HasPrefix(name, p) {
			return true
		}
	}
	return false
}

// AllowedRemote reports whether a remote candidate address may be tried.
func (p Policy) AllowedRemote(ip netip.Addr) bool {
	ip = ip.Unmap()
	if !ip.IsValid() || ip.IsUnspecified() || ip.IsMulticast() || tailscaleULA.Contains(ip) {
		return false
	}
	return p.Loopback || !ip.IsLoopback()
}

// Eligible returns the interfaces that payload may use right now.
func (p Policy) Eligible() ([]Interface, error) {
	prov := p.Provider
	if prov == nil {
		prov = systemInterfaces
	}
	all, err := prov()
	if err != nil {
		return nil, err
	}
	var out []Interface
	for _, i := range all {
		loop := false
		addrs := make([]netip.Prefix, 0, len(i.Addrs))
		for _, a := range i.Addrs {
			loop = loop || a.Addr().IsLoopback()
			if !tailscaleULA.Contains(a.Addr()) {
				addrs = append(addrs, a)
			}
		}
		i.Addrs = addrs
		if len(addrs) == 0 {
			continue
		}
		if loop && p.Loopback || !loop && nameAllowed(i.Name) {
			out = append(out, i)
		}
	}
	return out, nil
}

func nameAllowed(name string) bool {
	if runtime.GOOS == "windows" {
		return windowsPhysical(name)
	}
	return isPhysicalName(runtime.GOOS, name)
}

func systemInterfaces() ([]Interface, error) {
	ifs, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	var out []Interface
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagPointToPoint != 0 {
			continue
		}
		as, err := i.Addrs()
		if err != nil {
			continue
		}
		r := Interface{Name: i.Name, Index: i.Index, MTU: i.MTU}
		for _, a := range as {
			if n, ok := a.(*net.IPNet); ok {
				if ip, ok := netip.AddrFromSlice(n.IP); ok {
					ones, _ := n.Mask.Size()
					r.Addrs = append(r.Addrs, netip.PrefixFrom(ip.Unmap(), ones))
				}
			}
		}
		out = append(out, r)
	}
	return out, nil
}

// Net implements pion's transport.Net with bound sockets only.
type Net struct {
	*stdnet.Net
	policy Policy

	mu       sync.Mutex
	sockets  map[netip.AddrPort]string // local address -> interface it is bound to
	refused  int
	denied   int // of those, sockets the system wouldn't bind
	rerouted int // addresses that the system would send elsewhere
}

// NewNet returns a Net enforcing p. It fails if no interface is eligible.
func NewNet(p Policy) (*Net, error) {
	if runtime.GOOS == "android" && p.Provider == nil {
		return nil, fail.New(fail.NoPhysicalInterface, "Android's networks have not been provided")
	}
	el, err := p.Eligible()
	if err != nil {
		return nil, fail.Wrap(fail.NoPhysicalInterface, "listing interfaces", err)
	}
	if len(el) == 0 {
		return nil, fail.New(fail.NoPhysicalInterface, "no physical network interface is up")
	}
	// stdnet is only used for name resolution. Its constructor enumerates
	// interfaces, which Android forbids, so use the zero value.
	return &Net{Net: &stdnet.Net{}, policy: p, sockets: map[netip.AddrPort]string{}}, nil
}

// Interfaces returns eligible interfaces only.
func (n *Net) Interfaces() ([]*transport.Interface, error) {
	el, err := n.policy.Eligible()
	if err != nil {
		return nil, err
	}
	var out []*transport.Interface
	for _, i := range el {
		flags := net.FlagUp | net.FlagRunning
		if i.Addrs[0].Addr().IsLoopback() {
			flags |= net.FlagLoopback
		}
		t := transport.NewInterface(net.Interface{Index: i.Index, MTU: i.MTU, Name: i.Name, Flags: flags})
		for _, a := range i.Addrs {
			t.AddAddress(&net.IPNet{IP: a.Addr().AsSlice(), Mask: net.CIDRMask(a.Bits(), a.Addr().BitLen())})
		}
		out = append(out, t)
	}
	return out, nil
}

func (n *Net) InterfaceByName(name string) (*transport.Interface, error) {
	return n.find(func(i *transport.Interface) bool { return i.Name == name })
}

func (n *Net) InterfaceByIndex(ix int) (*transport.Interface, error) {
	return n.find(func(i *transport.Interface) bool { return i.Index == ix })
}

func (n *Net) find(ok func(*transport.Interface) bool) (*transport.Interface, error) {
	is, err := n.Interfaces()
	if err != nil {
		return nil, err
	}
	for _, i := range is {
		if ok(i) {
			return i, nil
		}
	}
	return nil, transport.ErrInterfaceNotFound
}

func (n *Net) interfaceFor(ip netip.Addr) (Interface, bool) {
	el, err := n.policy.Eligible()
	if err != nil {
		return Interface{}, false
	}
	for _, i := range el {
		for _, a := range i.Addrs {
			if a.Addr() == ip {
				return i, true
			}
		}
	}
	return Interface{}, false
}

// OnLink reports whether ip is in the subnet of an approved interface.
func (n *Net) OnLink(ip netip.Addr) bool {
	el, _ := n.policy.Eligible()
	for _, i := range el {
		for _, a := range i.Addrs {
			if a.Contains(ip.Unmap().WithZone("")) {
				return true
			}
		}
	}
	return false
}

func (n *Net) refuse(msg string) error {
	n.mu.Lock()
	n.refused++
	n.mu.Unlock()
	return fail.New(fail.DisallowedPath, msg)
}

// Refused counts sockets that were denied, for diagnostics.
func (n *Net) Refused() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.refused
}

// Denied reports whether the system refused every socket, as it does under a
// VPN that apps may not bypass.
func (n *Net) Denied() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.denied > 0 && len(n.sockets) == 0
}

// Rerouted reports whether an address was refused because the system would
// have sent its traffic through a VPN or another interface.
func (n *Net) Rerouted() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.rerouted > 0
}

// mayFollowRoutes reports whether a failed bind means that the system forbids
// choosing an interface. Tests replace these two.
var (
	mayFollowRoutes = func(err error) bool { return runtime.GOOS == "android" && errors.Is(err, syscall.EPERM) }
	routeSource     = systemSource
)

// ListenUDP opens a socket on laddr, bound to the interface that owns it.
func (n *Net) ListenUDP(network string, laddr *net.UDPAddr) (transport.UDPConn, error) {
	if laddr == nil || laddr.IP == nil || laddr.IP.IsUnspecified() {
		return nil, n.refuse("refusing a socket without a specific local address")
	}
	ip, _ := netip.AddrFromSlice(laddr.IP)
	ip = ip.Unmap()
	ifc, ok := n.interfaceFor(ip)
	if !ok {
		return nil, n.refuse("local address is not on an approved interface")
	}
	var bindErr error
	var follow bool
	lc := net.ListenConfig{Control: func(_, _ string, c syscall.RawConn) error {
		if err := c.Control(func(fd uintptr) { bindErr = bindSocket(fd, ifc, ip.Is6()) }); err != nil {
			return err
		}
		if bindErr != nil && mayFollowRoutes(bindErr) {
			follow, bindErr = true, nil
		}
		return bindErr
	}}
	pc, err := lc.ListenPacket(context.Background(), network, laddr.String())
	if err != nil {
		if bindErr != nil {
			n.mu.Lock()
			n.denied++
			n.mu.Unlock()
			return nil, errors.Join(n.refuse("could not bind the socket to its interface"), bindErr)
		}
		return nil, err
	}
	uc := pc.(*net.UDPConn)
	// Best effort: the OS may cap these.
	_ = uc.SetReadBuffer(4 << 20)
	_ = uc.SetWriteBuffer(4 << 20)
	la := uc.LocalAddr().(*net.UDPAddr).AddrPort()
	la = netip.AddrPortFrom(la.Addr().Unmap().WithZone(""), la.Port())
	n.mu.Lock()
	n.sockets[la] = ifc.Name
	n.mu.Unlock()
	bc := &boundConn{UDPConn: uc, onClose: func() {
		n.mu.Lock()
		delete(n.sockets, la)
		n.mu.Unlock()
	}}
	if follow {
		bc.routed = &routed{local: ip.WithZone(""), source: routeSource, known: map[netip.Addr]verdict{}, onDeny: func() {
			n.mu.Lock()
			n.rerouted++
			n.mu.Unlock()
		}}
	}
	return bc, nil
}

type boundConn struct {
	*net.UDPConn
	once    sync.Once
	onClose func()
	routed  *routed // nil when bound to an interface
}

func (b *boundConn) allow(to netip.AddrPort) error {
	if b.routed == nil {
		return nil
	}
	return b.routed.check(to)
}

func (b *boundConn) allowUDP(to *net.UDPAddr) error {
	if to == nil {
		return b.allow(netip.AddrPort{})
	}
	return b.allow(to.AddrPort())
}

func (b *boundConn) WriteTo(p []byte, to net.Addr) (int, error) {
	u, _ := to.(*net.UDPAddr)
	return b.WriteToUDP(p, u)
}

func (b *boundConn) WriteToUDP(p []byte, to *net.UDPAddr) (int, error) {
	if err := b.allowUDP(to); err != nil {
		return 0, err
	}
	return b.UDPConn.WriteToUDP(p, to)
}

func (b *boundConn) WriteToUDPAddrPort(p []byte, to netip.AddrPort) (int, error) {
	if err := b.allow(to); err != nil {
		return 0, err
	}
	return b.UDPConn.WriteToUDPAddrPort(p, to)
}

func (b *boundConn) WriteMsgUDP(p, oob []byte, to *net.UDPAddr) (int, int, error) {
	if err := b.allowUDP(to); err != nil {
		return 0, 0, err
	}
	return b.UDPConn.WriteMsgUDP(p, oob, to)
}

func (b *boundConn) WriteMsgUDPAddrPort(p, oob []byte, to netip.AddrPort) (int, int, error) {
	if err := b.allow(to); err != nil {
		return 0, 0, err
	}
	return b.UDPConn.WriteMsgUDPAddrPort(p, oob, to)
}

// These sockets are never connected, and the raw one would skip the checks.

func (b *boundConn) Write([]byte) (int, error) {
	return 0, fail.New(fail.Internal, "socket isn't connected")
}

func (b *boundConn) SyscallConn() (syscall.RawConn, error) {
	if b.routed != nil {
		return nil, fail.New(fail.DisallowedPath, "no raw access to a checked socket")
	}
	return b.UDPConn.SyscallConn()
}

func (b *boundConn) Close() error {
	b.once.Do(b.onClose)
	return b.UDPConn.Close()
}

// Payload never uses anything but ListenUDP sockets.

func (n *Net) ListenPacket(string, string) (net.PacketConn, error) {
	return nil, n.refuse("only bound UDP sockets are allowed")
}
func (n *Net) Dial(string, string) (net.Conn, error) {
	return nil, n.refuse("only bound UDP sockets are allowed")
}
func (n *Net) DialUDP(string, *net.UDPAddr, *net.UDPAddr) (transport.UDPConn, error) {
	return nil, n.refuse("only bound UDP sockets are allowed")
}
func (n *Net) DialTCP(string, *net.TCPAddr, *net.TCPAddr) (transport.TCPConn, error) {
	return nil, n.refuse("only bound UDP sockets are allowed")
}
func (n *Net) ListenTCP(string, *net.TCPAddr) (transport.TCPListener, error) {
	return nil, n.refuse("only bound UDP sockets are allowed")
}

// Verify confirms that the socket at local is one of ours and that its
// interface is still eligible, and returns the interface name.
func (n *Net) Verify(local netip.AddrPort) (string, error) {
	local = netip.AddrPortFrom(local.Addr().Unmap().WithZone(""), local.Port())
	n.mu.Lock()
	name, ok := n.sockets[local]
	n.mu.Unlock()
	if !ok {
		return "", fail.New(fail.DisallowedPath, "selected path does not use a bound socket")
	}
	if ifc, ok := n.interfaceFor(local.Addr()); !ok || ifc.Name != name {
		return "", fail.New(fail.DisallowedPath, "selected interface is no longer eligible")
	}
	return name, nil
}
