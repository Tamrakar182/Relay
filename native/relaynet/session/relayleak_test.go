package session

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/coordination/tailcatlink"
)

// testRelay runs a private DERP relay in this process, so its counters show
// exactly what was relayed and nothing leaves the machine.
func testRelay(t *testing.T) (*tailcfg.DERPRegion, func() int64) {
	d := derpserver.New(key.NewNode(), func(string, ...any) {})
	srv := httptest.NewUnstartedServer(derpserver.Handler(d))
	srv.Config.TLSNextProto = map[string]func(*http.Server, *tls.Conn, http.Handler){}
	srv.StartTLS()
	st, stopSTUN := stuntest.Serve(t)
	t.Cleanup(func() { srv.CloseClientConnections(); srv.Close(); d.Close(); stopSTUN() })
	region := &tailcfg.DERPRegion{RegionID: 1, RegionCode: "test", Nodes: []*tailcfg.DERPNode{{
		Name: "t1", RegionID: 1, HostName: "127.0.0.1", IPv4: "127.0.0.1", IPv6: "none",
		STUNPort: st.Port, DERPPort: srv.Listener.Addr().(*net.TCPAddr).Port,
		InsecureForTests: true, STUNTestIP: "127.0.0.1",
	}}}
	vars := d.ExpVar(false)
	return region, func() int64 {
		var m struct {
			Received int64 `json:"bytes_received"`
		}
		if err := json.Unmarshal([]byte(vars.String()), &m); err != nil {
			t.Fatal(err)
		}
		return m.Received
	}
}

func TestPayloadNeverUsesTheRelay(t *testing.T) {
	region, relayed := testRelay(t)
	ctx, cancel := context.WithTimeout(t.Context(), 45*time.Second)
	defer cancel()
	ln, err := tailcatlink.Listen(ctx, tailcatlink.Config{Region: region})
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	accepted := make(chan coordination.Channel, 1)
	go func() {
		if ch, err := ln.Accept(); err == nil {
			accepted <- ch
		}
	}()
	ca, err := tailcatlink.Dial(ctx, ln.Address(), "")
	if err != nil {
		t.Fatal(err)
	}
	defer ca.Close()
	// The stream only reaches the listener once something is sent on it.
	c1, c2 := configs(t, loopback())
	c1.Initiator = true
	res := make(chan result, 1)
	go func() { s, err := Connect(ctx, c1, ca); res <- result{s, err} }()
	var cb coordination.Channel
	select {
	case cb = <-accepted:
	case <-ctx.Done():
		t.Fatal("no channel")
	}
	defer cb.Close()
	b, err := Connect(ctx, c2, cb)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	ra := <-res
	if ra.err != nil {
		t.Fatal(ra.err)
	}
	defer ra.s.Close()

	setup := relayed()
	if setup == 0 {
		t.Fatal("relay counter doesn't work: coordination should have used it")
	}
	const size = 100 << 20
	d := transfer(t, ra.s, b, size)
	during := relayed() - setup
	t.Logf("relay carried %d bytes for setup and %d during a %d MiB transfer (%v)", setup, during, size>>20, d)
	if during > 64<<10 {
		t.Fatalf("%d bytes crossed the relay during the transfer", during)
	}
}
