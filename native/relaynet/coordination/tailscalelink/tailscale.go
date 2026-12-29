package tailscalelink

import (
	"context"
	"encoding/json"
	"net"
	"net/netip"
	"os"
	"slices"
	"strconv"
	"sync"

	"tailscale.com/client/local"
	"tailscale.com/feature/buildfeatures"
	"tailscale.com/ipn"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
	"tailscale.com/util/testenv"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
	"github.com/tamrakar/relay/native/relaynet/route"
)

const (
	port   = 7411
	method = "tailscale"
)

type State string

const (
	Starting      State = "starting"
	NeedsLogin    State = "needs_login"
	NeedsApproval State = "needs_approval"
	Connected     State = "connected"
	Failed        State = "failed"
)

type Status struct {
	State     State    `json:"state"`
	LoginURL  string   `json:"loginUrl,omitempty"`
	Addresses []string `json:"addresses,omitempty"`
}

type Config struct {
	AuthKey    string `json:"authKey"`
	Hostname   string `json:"hostname"`
	ControlURL string `json:"controlUrl"`
	WorkDir    string `json:"workDir"`
	Saved      string `json:"saved"`

	Interfaces route.Provider `json:"-"`
}

type Node struct {
	srv    *tsnet.Server
	client *local.Client
	dir    string
	stop   context.CancelFunc

	mu      sync.Mutex
	status  Status
	saved   map[ipn.StateKey][]byte
	version int64
	changed chan struct{}

	closeOnce sync.Once
}

func discard(string, ...any) {}

func Start(cfg Config) (*Node, error) {
	if buildfeatures.HasLogTail && !testenv.InTest() {
		return nil, fail.New(fail.Internal, "built with Tailscale's log upload")
	}
	if cfg.AuthKey == "" && (os.Getenv("TS_AUTHKEY") != "" || os.Getenv("TS_AUTH_KEY") != "") {
		return nil, fail.New(fail.InvalidArgument, "an environment variable would choose the Tailscale account")
	}
	n := &Node{status: Status{State: Starting}, saved: map[ipn.StateKey][]byte{}, changed: make(chan struct{})}
	if cfg.Saved != "" && json.Unmarshal([]byte(cfg.Saved), &n.saved) != nil {
		return nil, fail.New(fail.InvalidArgument, "malformed Tailscale state")
	}
	dir, err := os.MkdirTemp(cfg.WorkDir, "relay-tailscale-")
	if err != nil {
		return nil, fail.New(fail.Internal, "no place for Tailscale's working files")
	}
	if cfg.ControlURL == "" {
		cfg.ControlURL = ipn.DefaultControlURL
	}
	if cfg.Interfaces != nil {
		netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) { return systemInterfaces(cfg.Interfaces) })
	}
	ctx, stop := context.WithCancel(context.Background())
	n.dir, n.stop = dir, stop
	n.srv = &tsnet.Server{
		Dir: dir, Store: store{n}, Hostname: cfg.Hostname, AuthKey: cfg.AuthKey, ControlURL: cfg.ControlURL,
		UserLogf: discard, Logf: discard,
	}
	if n.client, err = n.srv.LocalClient(); err != nil {
		n.Close()
		return nil, fail.New(fail.CoordinationFailed, "starting Tailscale")
	}
	go n.watch(ctx)
	return n, nil
}

func systemInterfaces(provider route.Provider) ([]netmon.Interface, error) {
	list, err := provider()
	if err != nil {
		return nil, err
	}
	out := make([]netmon.Interface, len(list))
	for i, v := range list {
		addrs := make([]net.Addr, len(v.Addrs))
		for k, p := range v.Addrs {
			addrs[k] = &net.IPNet{IP: p.Addr().AsSlice(), Mask: net.CIDRMask(p.Bits(), p.Addr().BitLen())}
		}
		flags := net.FlagUp | net.FlagRunning | net.FlagBroadcast | net.FlagMulticast
		out[i] = netmon.Interface{Interface: &net.Interface{Index: v.Index, MTU: v.MTU, Name: v.Name, Flags: flags}, AltAddrs: addrs}
	}
	return out, nil
}

func (n *Node) NetworkChanged() {
	if m, ok := n.srv.Sys().NetMon.GetOK(); ok {
		m.InjectEvent()
	}
}

func (n *Node) watch(ctx context.Context) {
	w, err := n.client.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		n.set(Status{State: Failed})
		return
	}
	defer w.Close()
	joined := false
	for {
		m, err := w.Next()
		if err != nil {
			if ctx.Err() == nil {
				n.set(Status{State: Failed})
			}
			return
		}
		if m.ErrMessage != nil {
			n.set(Status{State: Failed})
		}
		if m.State != nil {
			switch *m.State {
			case ipn.Running:
				joined = true
				n.set(Status{State: Connected, Addresses: n.addresses()})
			case ipn.NeedsMachineAuth:
				n.set(Status{State: NeedsApproval})
			case ipn.NeedsLogin:
				if joined {
					joined = false
					n.set(Status{State: Starting})
					_ = n.client.StartLoginInteractive(ctx)
				}
			case ipn.Starting:
				if n.Status().State != Connected {
					n.set(Status{State: Starting})
				}
			}
		}
		if m.BrowseToURL != nil && *m.BrowseToURL != "" {
			n.set(Status{State: NeedsLogin, LoginURL: *m.BrowseToURL})
		}
		if m.SelfChange != nil && n.Status().State == Connected {
			n.set(Status{State: Connected, Addresses: n.addresses()})
		}
	}
}

func (n *Node) addresses() []string {
	var out []string
	v4, v6 := n.srv.TailscaleIPs()
	for _, ip := range []netip.Addr{v4, v6} {
		if ip.IsValid() {
			out = append(out, net.JoinHostPort(ip.String(), strconv.Itoa(port)))
		}
	}
	return out
}

func (n *Node) bump() {
	n.version++
	close(n.changed)
	n.changed = make(chan struct{})
}

func (n *Node) set(s Status) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.status.State == s.State && n.status.LoginURL == s.LoginURL && slices.Equal(n.status.Addresses, s.Addresses) {
		return
	}
	n.status = s
	n.bump()
}

func (n *Node) Status() Status {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.status
}

func (n *Node) Wait(ctx context.Context, seen int64) (int64, error) {
	for {
		n.mu.Lock()
		version, changed := n.version, n.changed
		n.mu.Unlock()
		if version != seen {
			return version, nil
		}
		select {
		case <-changed:
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}
}

func (n *Node) Save() (string, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	b, err := json.Marshal(n.saved)
	if err != nil {
		return "", fail.New(fail.Internal, "encoding Tailscale state")
	}
	return string(b), nil
}

func (n *Node) Listen(id *identity.Identity, allow func(identity.DeviceID) bool) (*coordination.Listener, error) {
	ln, err := n.srv.Listen("tcp", ":"+strconv.Itoa(port))
	if err != nil {
		return nil, fail.New(fail.CoordinationFailed, "listening on Tailscale")
	}
	return coordination.Serve(id, ln, method, allow)
}

func (n *Node) Dial(ctx context.Context, id *identity.Identity, address string, peer identity.DeviceID) (coordination.Channel, error) {
	at, err := netip.ParseAddrPort(address)
	if err != nil {
		return nil, fail.New(fail.InvalidArgument, "malformed Tailscale address")
	}
	if n.Status().State != Connected || !n.knows(ctx, at.Addr()) {
		return nil, fail.New(fail.CoordinationFailed, "not on this tailnet")
	}
	return coordination.DialWith(ctx, n.srv.Dial, method, id, address, peer)
}

func (n *Node) knows(ctx context.Context, ip netip.Addr) bool {
	st, err := n.client.Status(ctx)
	if err != nil {
		return false
	}
	for _, p := range st.Peer {
		if slices.Contains(p.TailscaleIPs, ip) {
			return true
		}
	}
	return false
}

func (n *Node) Close() error {
	n.closeOnce.Do(func() {
		n.stop()
		n.srv.Close()
		os.RemoveAll(n.dir)
	})
	return nil
}

type store struct{ n *Node }

func (s store) ReadState(id ipn.StateKey) ([]byte, error) {
	s.n.mu.Lock()
	defer s.n.mu.Unlock()
	b, ok := s.n.saved[id]
	if !ok {
		return nil, ipn.ErrStateNotExist
	}
	return slices.Clone(b), nil
}

func (s store) WriteState(id ipn.StateKey, b []byte) error {
	s.n.mu.Lock()
	defer s.n.mu.Unlock()
	if b == nil {
		delete(s.n.saved, id)
	} else {
		s.n.saved[id] = slices.Clone(b)
	}
	s.n.bump()
	return nil
}
