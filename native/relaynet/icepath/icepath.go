package icepath

import (
	"net"
	"net/netip"
	"time"

	"github.com/pion/ice/v4"
	"github.com/pion/logging"
	"github.com/pion/stun/v4"
	"github.com/pion/transport/v5"

	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/route"
)

var DefaultSTUN = []string{"stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"}

type Config struct {
	STUN         []string
	Policy       route.Policy
	SimulatedNet transport.Net
}

type Path struct {
	Interface  string       `json:"interface"`
	Medium     route.Medium `json:"medium,omitempty"`
	LocalType  string       `json:"localType"`
	RemoteType string       `json:"remoteType"`
	IPv6       bool         `json:"ipv6"`
	Local      bool         `json:"local"`
	Simulated  bool         `json:"simulated,omitempty"`
}

type Agent struct {
	*ice.Agent
	net    *route.Net
	policy route.Policy
}

func New(cfg Config) (*Agent, error) {
	urls := cfg.STUN
	if urls == nil {
		urls = DefaultSTUN
	}
	var uris []*stun.URI
	for _, u := range urls {
		p, err := stun.ParseURI(u)
		if err != nil {
			return nil, fail.New(fail.InvalidArgument, "malformed STUN URI")
		}
		if p.Scheme != stun.SchemeTypeSTUN {
			return nil, fail.New(fail.InvalidArgument, "only stun: servers are allowed")
		}
		uris = append(uris, p)
	}
	a := &Agent{policy: cfg.Policy}
	var n transport.Net = cfg.SimulatedNet
	if n == nil {
		rn, err := route.NewNet(cfg.Policy)
		if err != nil {
			return nil, err
		}
		a.net, n = rn, rn
	}
	quiet := logging.NewDefaultLoggerFactory()
	quiet.DefaultLogLevel = logging.LogLevelDisabled
	opts := []ice.AgentOption{
		ice.WithNet(n),
		ice.WithUrls(uris),
		ice.WithLoggerFactory(quiet),
		ice.WithCandidateTypes([]ice.CandidateType{ice.CandidateTypeHost, ice.CandidateTypeServerReflexive}),
		ice.WithNetworkTypes([]ice.NetworkType{ice.NetworkTypeUDP4, ice.NetworkTypeUDP6}),
		ice.WithMulticastDNSMode(ice.MulticastDNSModeDisabled),
		ice.WithInterfaceFilter(func(string) bool { return true }),
		ice.WithRemoteIPFilter(func(ip net.IP) bool {
			ad, ok := netip.AddrFromSlice(ip)
			return ok && cfg.Policy.AllowedRemote(ad)
		}),
		ice.WithRevealRelatedAddresses(),
		ice.WithDisconnectedTimeout(4 * time.Second),
		ice.WithFailedTimeout(8 * time.Second),
		ice.WithKeepaliveInterval(time.Second),
		ice.WithSTUNGatherTimeout(4 * time.Second),
	}
	if cfg.Policy.Loopback {
		opts = append(opts, ice.WithIncludeLoopback())
	}
	ag, err := ice.NewAgentWithOptions(opts...)
	if err != nil {
		return nil, fail.Wrap(fail.ICEFailed, "creating ICE agent", err)
	}
	a.Agent = ag
	return a, nil
}

func (a *Agent) AddRemote(raw string) error {
	c, err := ice.UnmarshalCandidate(raw)
	if err != nil {
		return fail.New(fail.CoordinationFailed, "malformed candidate")
	}
	if c.Type() == ice.CandidateTypeRelay {
		return fail.New(fail.DisallowedPath, "relay candidate refused")
	}
	ip, err := netip.ParseAddr(c.Address())
	if err != nil || !a.policy.AllowedRemote(ip) {
		return nil
	}
	return a.AddRemoteCandidate(c)
}

func (a *Agent) Denied() bool { return a.net != nil && a.net.Denied() }

func (a *Agent) Rerouted() bool { return a.net != nil && a.net.Rerouted() }

func (a *Agent) Lost(p Path) bool { return a.net != nil && a.net.Lost(p.Interface) }

func (a *Agent) Verify(local, remote ice.Candidate) (Path, error) {
	p := Path{LocalType: local.Type().String(), RemoteType: remote.Type().String(),
		IPv6: local.NetworkType().IsIPv6(), Simulated: a.net == nil}
	if local.Type() == ice.CandidateTypeRelay || remote.Type() == ice.CandidateTypeRelay {
		return p, fail.New(fail.DisallowedPath, "relay candidate selected")
	}
	if ip, err := netip.ParseAddr(remote.Address()); err == nil {
		p.Local = ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLoopback() || a.net != nil && a.net.OnLink(ip)
	}
	if a.net == nil {
		return p, nil
	}
	host, port := local.Address(), local.Port()
	if r := local.RelatedAddress(); r != nil && local.Type() != ice.CandidateTypeHost {
		host, port = r.Address, r.Port
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return p, fail.New(fail.DisallowedPath, "selected path has no local address")
	}
	p.Interface, err = a.net.Verify(netip.AddrPortFrom(ip, uint16(port)))
	if err == nil {
		p.Medium = a.net.Medium(p.Interface)
	}
	return p, err
}
