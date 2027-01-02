package route

import (
	"errors"
	"net"
	"net/netip"
	"runtime"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

func TestInterfaceNames(t *testing.T) {
	for _, c := range []struct {
		goos, name string
		want       bool
	}{
		{"darwin", "en0", true}, {"darwin", "utun4", false}, {"darwin", "bridge100", false},
		{"darwin", "awdl0", false}, {"darwin", "ppp0", false}, {"darwin", "feth1", false},
		{"ios", "en0", true}, {"ios", "pdp_ip0", true}, {"ios", "utun4", false}, {"ios", "awdl0", false},
		{"linux", "wlp3s0", true}, {"linux", "enp4s0", true}, {"linux", "eth0", true},
		{"linux", "tailscale0", false}, {"linux", "wg0", false}, {"linux", "tun0", false},
		{"linux", "docker0", false}, {"linux", "veth12", false},
		{"android", "wlan0", true}, {"android", "ccmni1", true}, {"android", "rmnet_data2", true},
		{"android", "tun0", false}, {"plan9", "en0", false},
	} {
		if got := isPhysicalName(c.goos, c.name); got != c.want {
			t.Errorf("%s/%s = %v, want %v", c.goos, c.name, got, c.want)
		}
	}
}

func TestVPNOnlyDeviceIsRefused(t *testing.T) {
	p := Policy{Provider: func() ([]Interface, error) {
		return []Interface{{Name: "utun4", Index: 9, Addrs: []netip.Prefix{netip.MustParsePrefix("100.101.102.103/32")}}}, nil
	}}
	if _, err := NewNet(p); fail.CodeOf(err) != fail.NoPhysicalInterface {
		t.Fatalf("got %v", err)
	}
}

func TestMediumOfInterfaces(t *testing.T) {
	n := &Net{policy: Policy{Loopback: true, Provider: func() ([]Interface, error) {
		return []Interface{{Name: "lo", Medium: Mobile, Addrs: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/8")}}}, nil
	}}}
	if got := n.Medium("lo"); got != Mobile {
		t.Errorf("provided medium = %q", got)
	}
	if got := n.Medium("nope0"); got != "" {
		t.Errorf("unknown interface = %q", got)
	}
	if real, ip := physical(t); true {
		i, _ := real.interfaceFor(ip)
		if got := real.Medium(i.Name); got != WiFi && got != Cable {
			t.Errorf("%s = %q", i.Name, got)
		} else {
			t.Logf("%s = %s", i.Name, got)
		}
	}
}

func TestMobileDataIsTheLastChoice(t *testing.T) {
	at := func(name string, m Medium, ip string) Interface {
		return Interface{Name: name, Medium: m, Addrs: []netip.Prefix{netip.MustParsePrefix(ip)}}
	}
	n := &Net{policy: Policy{Loopback: true, Provider: func() ([]Interface, error) {
		return []Interface{at("a", Mobile, "127.0.0.1/8"), at("b", WiFi, "127.0.0.2/8"), at("c", Cable, "127.0.0.3/8"), at("d", WiFi, "127.0.0.4/8")}, nil
	}}}
	list, err := n.Interfaces()
	if err != nil {
		t.Fatal(err)
	}
	var got string
	for _, i := range list {
		got += i.Name
	}
	if got != "cbda" {
		t.Errorf("order = %s", got)
	}
}

func TestRemotePolicy(t *testing.T) {
	p := Policy{}
	for ip, want := range map[string]bool{
		"192.168.1.4": true, "203.0.113.9": true, "100.70.1.2": true, "2001:db8::1": true,
		"127.0.0.1": false, "0.0.0.0": false, "224.0.0.1": false, "::ffff:127.0.0.1": false,
		"fd7a:115c:a1e0::1": false,
	} {
		if got := p.AllowedRemote(netip.MustParseAddr(ip)); got != want {
			t.Errorf("%s = %v, want %v", ip, got, want)
		}
	}
}

func physical(t *testing.T) (*Net, netip.Addr) {
	t.Helper()
	n, err := NewNet(Policy{})
	if err != nil {
		t.Skip("no physical interface on this machine")
	}
	el, _ := n.policy.Eligible()
	for _, i := range el {
		for _, a := range i.Addrs {
			if a.Addr().Is4() {
				return n, a.Addr()
			}
		}
	}
	t.Skip("no IPv4 address")
	return nil, netip.Addr{}
}

func TestOnlyBoundSockets(t *testing.T) {
	n, ip := physical(t)
	for _, l := range []*net.UDPAddr{nil, {}, {IP: net.IPv4zero}, {IP: net.IPv6unspecified}, {IP: net.IPv4(127, 0, 0, 1)}} {
		if c, err := n.ListenUDP("udp", l); err == nil {
			c.Close()
			t.Errorf("%v was allowed", l)
		}
	}
	if _, err := n.Dial("udp", "192.0.2.1:1"); err == nil {
		t.Error("Dial was allowed")
	}
	if n.Refused() != 6 {
		t.Errorf("refused = %d", n.Refused())
	}
	c, err := n.ListenUDP("udp4", &net.UDPAddr{IP: ip.AsSlice()})
	if err != nil {
		t.Fatal(err)
	}
	la := c.LocalAddr().(*net.UDPAddr).AddrPort()
	if name, err := n.Verify(la); err != nil || name == "" {
		t.Errorf("Verify = %q, %v", name, err)
	}
	c.Close()
	if _, err := n.Verify(la); fail.CodeOf(err) != fail.DisallowedPath {
		t.Errorf("closed socket still verified: %v", err)
	}
}

func TestBindingRestrictsRouting(t *testing.T) {
	if runtime.GOOS != "darwin" {
		t.Skip("checked on macOS only")
	}
	_, ip := physical(t)
	lan := &net.UDPAddr{IP: ip.AsSlice(), Port: 9}
	lan.IP[3] ^= 0xfe
	send := func(i *net.Interface) (netip.Addr, error) {
		var bindErr error
		d := net.Dialer{Control: func(_, _ string, c syscall.RawConn) error {
			c.Control(func(fd uintptr) {
				if i != nil {
					bindErr = bindSocket(fd, Interface{Name: i.Name, Index: i.Index}, false)
				}
			})
			return bindErr
		}}
		c, err := d.DialContext(t.Context(), "udp4", lan.String())
		if err != nil {
			return netip.Addr{}, err
		}
		defer c.Close()
		_, err = c.Write([]byte("x"))
		return c.LocalAddr().(*net.UDPAddr).AddrPort().Addr().Unmap(), err
	}
	if _, err := send(nil); err != nil {
		t.Skipf("no route to the LAN: %v", err)
	}
	ifs, _ := net.Interfaces()
	tried := 0
	for _, i := range ifs {
		if i.Flags&net.FlagPointToPoint == 0 || i.Flags&net.FlagUp == 0 {
			continue
		}
		tried++
		from, err := send(&i)
		if errors.Is(err, syscall.ENETUNREACH) {
			continue
		}
		own := false
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			own = own || a.(*net.IPNet).IP.Equal(from.AsSlice())
		}
		if err != nil || !own {
			t.Errorf("socket bound to %s left as another interface: %v", i.Name, err)
		}
	}
	if tried == 0 {
		t.Skip("no tunnel interface to test with")
	}
}

func TestInterfaceDisappears(t *testing.T) {
	ip := netip.MustParsePrefix("127.0.0.1/8")
	lo, _ := net.InterfaceByName("lo0")
	if lo == nil {
		lo, _ = net.InterfaceByName("lo")
	}
	up := true
	n, err := NewNet(Policy{Loopback: true, Provider: func() ([]Interface, error) {
		if !up {
			return nil, nil
		}
		return []Interface{{Name: lo.Name, Index: lo.Index, Addrs: []netip.Prefix{ip}}}, nil
	}})
	if err != nil {
		t.Fatal(err)
	}
	c, err := n.ListenUDP("udp4", &net.UDPAddr{IP: ip.Addr().AsSlice()})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	up = false
	if _, err := n.Verify(c.LocalAddr().(*net.UDPAddr).AddrPort()); fail.CodeOf(err) != fail.DisallowedPath {
		t.Fatalf("got %v", err)
	}
}

func TestAndroidNames(t *testing.T) {
	for name, want := range map[string]bool{
		"wlan0": true, "rmnet_data2": true, "ccmni1": true, "radio0": true, "seth_lte0": true,
		"tun0": false, "tun1": false, "ppp0": false, "wg0": false, "ipsec7": false, "tailscale0": false, "": false,
	} {
		if isPhysicalName("android", name) != want {
			t.Errorf("%q: want %v", name, want)
		}
	}
	if isPhysicalName("linux", "radio0") || isPhysicalName("darwin", "utun3") {
		t.Error("unknown desktop interface accepted")
	}
}

func TestOnLink(t *testing.T) {
	n := &Net{policy: Policy{Loopback: true, Provider: func() ([]Interface, error) {
		return []Interface{{Name: "lo", Addrs: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/8"), netip.MustParsePrefix("2001:db8:1::5/64")}}}, nil
	}}}
	if !n.OnLink(netip.MustParseAddr("2001:db8:1::9")) || n.OnLink(netip.MustParseAddr("2001:db8:2::9")) {
		t.Error("wrong subnet decision")
	}
}

func TestFollowsRoutesOnlyToItsOwnInterface(t *testing.T) {
	defer func(a func(error) bool, b func(netip.AddrPort) (netip.Addr, error)) {
		mayFollowRoutes, routeSource = a, b
	}(mayFollowRoutes, routeSource)
	mayFollowRoutes = func(error) bool { return true }
	lo := netip.MustParseAddr("127.0.0.1")
	var vpn atomic.Bool
	routeSource = func(to netip.AddrPort) (netip.Addr, error) {
		if vpn.Load() || !to.Addr().IsLoopback() {
			return netip.MustParseAddr("100.101.102.103"), nil
		}
		return lo, nil
	}
	n, err := NewNet(Policy{Loopback: true, Provider: func() ([]Interface, error) {
		return []Interface{{Name: "nope0", Index: 99999, Addrs: []netip.Prefix{netip.PrefixFrom(lo, 8)}}}, nil
	}})
	if err != nil {
		t.Fatal(err)
	}
	c, err := n.ListenUDP("udp4", &net.UDPAddr{IP: lo.AsSlice()})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	here := c.LocalAddr().(*net.UDPAddr)
	elsewhere := &net.UDPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 9}
	if _, err := c.WriteTo([]byte("x"), here); err != nil {
		t.Errorf("a route over the interface was refused: %v", err)
	}
	if n.Rerouted() {
		t.Error("counted a refusal that didn't happen")
	}
	bc := c.(*boundConn)
	for name, write := range map[string]func() error{
		"WriteTo":             func() error { _, err := bc.WriteTo([]byte("x"), elsewhere); return err },
		"WriteToUDP":          func() error { _, err := bc.WriteToUDP([]byte("x"), elsewhere); return err },
		"WriteToUDPAddrPort":  func() error { _, err := bc.WriteToUDPAddrPort([]byte("x"), elsewhere.AddrPort()); return err },
		"WriteMsgUDP":         func() error { _, _, err := bc.WriteMsgUDP([]byte("x"), nil, elsewhere); return err },
		"WriteMsgUDPAddrPort": func() error { _, _, err := bc.WriteMsgUDPAddrPort([]byte("x"), nil, elsewhere.AddrPort()); return err },
	} {
		if err := write(); fail.CodeOf(err) != fail.DisallowedPath {
			t.Errorf("%s through the VPN: %v", name, err)
		}
	}
	if !n.Rerouted() {
		t.Error("refusals weren't counted")
	}
	vpn.Store(true)
	time.Sleep(checkEvery + 50*time.Millisecond)
	if _, err := c.WriteTo([]byte("x"), here); fail.CodeOf(err) != fail.DisallowedPath {
		t.Errorf("kept sending after the route changed: %v", err)
	}
}

func TestSystemSource(t *testing.T) {
	got, err := systemSource(netip.MustParseAddrPort("127.0.0.1:9"))
	if err != nil || got != netip.MustParseAddr("127.0.0.1") {
		t.Errorf("got %v, %v", got, err)
	}
}
