package tailscalelink

import (
	"cmp"
	"context"
	"crypto/tls"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/net/netmon"
	"tailscale.com/net/netns"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/icepath"
	"github.com/tamrakar/relay/native/relaynet/identity"
	"github.com/tamrakar/relay/native/relaynet/route"
	"github.com/tamrakar/relay/native/relaynet/session"
)

func silent(string, ...any) {}

func control(t *testing.T, change func(*testcontrol.Server)) (*testcontrol.Server, string, func() int64) {
	return controlAt(t, "127.0.0.1", change)
}

func controlAt(t *testing.T, host string, change func(*testcontrol.Server)) (*testcontrol.Server, string, func() int64) {
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	d := derpserver.New(key.NewNode(), silent)
	relay := httptest.NewUnstartedServer(derpserver.Handler(d))
	relay.Config.TLSNextProto = map[string]func(*http.Server, *tls.Conn, http.Handler){}
	relay.StartTLS()
	stun, stopSTUN := stuntest.Serve(t)
	t.Cleanup(func() { relay.CloseClientConnections(); relay.Close(); d.Close(); stopSTUN() })
	c := &testcontrol.Server{
		Logf: silent,
		DERPMap: &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{1: {
			RegionID: 1, RegionCode: "test", Nodes: []*tailcfg.DERPNode{{
				Name: "t1", RegionID: 1, HostName: host, IPv4: host, IPv6: "none",
				STUNPort: stun.Port, DERPPort: relay.Listener.Addr().(*net.TCPAddr).Port,
				InsecureForTests: true, STUNTestIP: host,
			}},
		}}},
	}
	if change != nil {
		change(c)
	}
	c.HTTPTestServer = httptest.NewUnstartedServer(c)
	c.HTTPTestServer.Start()
	t.Cleanup(c.HTTPTestServer.Close)
	vars := d.ExpVar(false)
	return c, c.HTTPTestServer.URL, func() int64 {
		var m struct {
			Received int64 `json:"bytes_received"`
		}
		if err := json.Unmarshal([]byte(vars.String()), &m); err != nil {
			t.Fatal(err)
		}
		return m.Received
	}
}

func start(t *testing.T, cfg Config) *Node {
	t.Helper()
	cfg.WorkDir = t.TempDir()
	n, err := Start(cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { n.Close() })
	return n
}

func await(t *testing.T, n *Node, want State) Status {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	seen := int64(-1)
	for {
		v, err := n.Wait(ctx, seen)
		if err != nil {
			t.Fatalf("no %q, last was %+v", want, n.Status())
		}
		if s := n.Status(); s.State == want {
			return s
		}
		seen = v
	}
}

func newID(t *testing.T) *identity.Identity {
	id, err := identity.Generate()
	if err != nil {
		t.Fatal(err)
	}
	return id
}

func dialUntil(t *testing.T, n *Node, id *identity.Identity, at string, peer identity.DeviceID) coordination.Channel {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	for {
		ch, err := n.Dial(ctx, id, at, peer)
		if err == nil {
			t.Cleanup(func() { ch.Close() })
			return ch
		}
		if ctx.Err() != nil {
			t.Fatal(err)
		}
		time.Sleep(100 * time.Millisecond)
	}
}

func TestCoordinatesOverTheTailnetAndSendsDataDirectly(t *testing.T) {
	_, url, relayed := control(t, func(c *testcontrol.Server) { c.RequireAuthKey = "tskey-test" })
	a, b := newID(t), newID(t)
	na := start(t, Config{AuthKey: "tskey-test", Hostname: "a", ControlURL: url})
	nb := start(t, Config{AuthKey: "tskey-test", Hostname: "b", ControlURL: url})
	await(t, na, Connected)
	at := await(t, nb, Connected).Addresses
	if len(at) == 0 {
		t.Fatal("no address")
	}
	ln, err := nb.Listen(b, func(id identity.DeviceID) bool { return id == a.ID() })
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()

	stranger := newID(t)
	if ch, err := na.Dial(t.Context(), stranger, at[0], b.ID()); err == nil {
		if _, err := ch.Recv(t.Context()); err == nil {
			t.Fatal("an unknown device was accepted because it is on the tailnet")
		}
		ch.Close()
	}

	ca := dialUntil(t, na, a, at[0], b.ID())
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	defer cancel()
	got, err := ln.Accept(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer got.Close()
	if ca.Method() != "tailscale" || got.Method() != "tailscale" || got.Peer != a.ID() {
		t.Fatalf("%s %s %s", ca.Method(), got.Method(), got.Peer)
	}
	ice := icepath.Config{STUN: []string{}, Policy: route.Policy{Loopback: true}}
	type result struct {
		s   *session.Session
		err error
	}
	res := make(chan result, 1)
	go func() {
		s, err := session.Connect(ctx, session.Config{Identity: a, Peer: b.ID(), Initiator: true, ICE: ice}, ca)
		res <- result{s, err}
	}()
	sb, err := session.Connect(ctx, session.Config{Identity: b, Peer: a.ID(), ICE: ice}, got.Channel)
	if err != nil {
		t.Fatal(err)
	}
	defer sb.Close()
	ra := <-res
	if ra.err != nil {
		t.Fatal(ra.err)
	}
	defer ra.s.Close()

	stats := func() (sum uint64) {
		st, err := na.client.Status(ctx)
		if err != nil {
			t.Fatal(err)
		}
		for _, p := range st.Peer {
			sum += uint64(p.RxBytes + p.TxBytes)
		}
		return
	}
	relayBefore, tailnetBefore := relayed(), stats()
	if tailnetBefore == 0 {
		t.Fatal("the tailnet counter doesn't work: setup should have used it")
	}
	const size = 50 << 20
	go func() {
		if st, err := ra.s.OpenUniStreamSync(ctx); err == nil {
			st.Write(make([]byte, size))
			st.Close()
		}
	}()
	st, err := sb.AcceptUniStream(ctx)
	if err != nil {
		t.Fatal(err)
	}
	n, buf := 0, make([]byte, 64<<10)
	for err == nil {
		var k int
		k, err = st.Read(buf)
		n += k
	}
	viaRelay, viaTailnet := relayed()-relayBefore, stats()-tailnetBefore
	t.Logf("%d MiB received; the relay carried %d bytes and the tailnet %d meanwhile", n>>20, viaRelay, viaTailnet)
	if n != size || viaRelay > 64<<10 || viaTailnet > 64<<10 {
		t.Fatal("the transfer didn't stay direct")
	}
}

func TestSavedStateRejoinsWithoutAKey(t *testing.T) {
	c, url, _ := control(t, nil)
	n := start(t, Config{AuthKey: "tskey-test", Hostname: "a", ControlURL: url})
	first := await(t, n, Connected).Addresses
	saved, err := n.Save()
	if err != nil {
		t.Fatal(err)
	}
	n.Close()
	if left, _ := os.ReadDir(n.dir); len(left) > 0 {
		t.Fatalf("working files stayed: %v", left)
	}
	again := start(t, Config{Hostname: "a", ControlURL: url, Saved: saved})
	second := await(t, again, Connected).Addresses
	if strings.Join(first, ",") != strings.Join(second, ",") || c.NumNodes() != 1 {
		t.Fatalf("%v became %v with %d nodes", first, second, c.NumNodes())
	}
}

func TestLoginLink(t *testing.T) {
	c, url, _ := control(t, func(c *testcontrol.Server) { c.RequireAuth = true })
	n := start(t, Config{Hostname: "a", ControlURL: url})
	link := await(t, n, NeedsLogin).LoginURL
	if !strings.HasPrefix(link, url) {
		t.Fatalf("got %q", link)
	}
	if _, err := n.Dial(t.Context(), newID(t), "100.64.0.9:7411", newID(t).ID()); fail.CodeOf(err) != fail.CoordinationFailed {
		t.Fatalf("dialing before login: %v", err)
	}
	if !c.CompleteAuth(link) {
		t.Fatal("login refused")
	}
	await(t, n, Connected)
}

func TestWaitsForApproval(t *testing.T) {
	c, url, _ := control(t, func(c *testcontrol.Server) { c.RequireMachineAuth = true })
	n := start(t, Config{AuthKey: "tskey-test", Hostname: "a", ControlURL: url})
	await(t, n, NeedsApproval)
	for _, k := range c.AllNodes() {
		if !c.CompleteDeviceApproval(url, url+"/admin", &k.Key) {
			t.Fatal("approval refused")
		}
	}
	await(t, n, Connected)
}

func TestRefusedKeyIsReported(t *testing.T) {
	_, url, _ := control(t, func(c *testcontrol.Server) { c.RequireAuthKey = "tskey-test" })
	await(t, start(t, Config{AuthKey: "tskey-wrong", Hostname: "a", ControlURL: url}), Failed)
}

func TestWorksWithInterfacesFromTheSystem(t *testing.T) {
	t.Cleanup(func() { netmon.RegisterInterfaceGetter(nil) })
	_, url, _ := control(t, nil)
	var asked atomic.Int64
	n := start(t, Config{AuthKey: "tskey-test", Hostname: "a", ControlURL: url, Interfaces: func() ([]route.Interface, error) {
		asked.Add(1)
		return []route.Interface{{Name: "wlan0", Index: 9, MTU: 1500, Addrs: []netip.Prefix{netip.MustParsePrefix("192.168.7.2/24")}}}, nil
	}})
	await(t, n, Connected)
	before := asked.Load()
	n.NetworkChanged()
	for range 100 {
		if asked.Load() > before {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("a network change went unnoticed; asked %d times", before)
}

func TestEnvironmentNeverChoosesTheAccount(t *testing.T) {
	t.Setenv("TS_AUTHKEY", "tskey-of-someone")
	if _, err := Start(Config{Hostname: "a", ControlURL: "http://127.0.0.1:1", WorkDir: t.TempDir()}); fail.CodeOf(err) != fail.InvalidArgument {
		t.Fatalf("got %v", err)
	}
}

func TestServeControlForOtherTests(t *testing.T) {
	file := os.Getenv("RELAY_FAKE_CONTROL_FILE")
	if file == "" {
		t.Skip("only used by scripts/test-tailscale.sh")
	}
	_, url, _ := controlAt(t, cmp.Or(os.Getenv("RELAY_FAKE_CONTROL_HOST"), "127.0.0.1"), func(c *testcontrol.Server) { c.RequireAuthKey = "tskey-test" })
	if err := os.WriteFile(file, []byte(url), 0o600); err != nil {
		t.Fatal(err)
	}
	for {
		time.Sleep(200 * time.Millisecond)
		if _, err := os.Stat(file); err != nil {
			return
		}
	}
}
