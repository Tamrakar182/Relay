package local

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"net"
	"strings"
	"sync"
	"time"
)

var errClosed = errors.New("closed")

type Conn struct {
	ctx     context.Context
	cancel  context.CancelFunc
	mu      sync.Mutex
	c       net.Conn
	timeout time.Duration
}

func NewConn() *Conn {
	ctx, cancel := context.WithCancel(context.Background())
	return &Conn{ctx: ctx, cancel: cancel}
}

func (c *Conn) Connect(address string, timeout time.Duration) error {
	d := net.Dialer{Timeout: timeout, KeepAlive: -1}
	raw, err := d.DialContext(c.ctx, "tcp4", address)
	if err != nil {
		return err
	}
	return c.use(raw)
}

func (c *Conn) use(raw net.Conn) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.ctx.Err() != nil {
		raw.Close()
		return errClosed
	}
	c.c = raw
	return nil
}

func (c *Conn) current() (net.Conn, time.Duration, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.c == nil || c.ctx.Err() != nil {
		return nil, 0, errClosed
	}
	return c.c, c.timeout, nil
}

func (c *Conn) SetReadTimeout(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.timeout = d
}

func (c *Conn) Secure(key, certificate []byte, expected string, server bool) (string, error) {
	raw, timeout, err := c.current()
	if err != nil {
		return "", err
	}
	private, err := x509.ParsePKCS8PrivateKey(key)
	if err != nil {
		return "", err
	}
	config := &tls.Config{
		Certificates:           []tls.Certificate{{Certificate: [][]byte{certificate}, PrivateKey: private}},
		MinVersion:             tls.VersionTLS12,
		ClientAuth:             tls.RequestClientCert,
		InsecureSkipVerify:     true,
		SessionTicketsDisabled: true,
		VerifyConnection:       func(s tls.ConnectionState) error { return verify(s, expected, server) },
	}
	secured := tls.Client(raw, config)
	if server {
		secured = tls.Server(raw, config)
	}
	if timeout > 0 {
		raw.SetDeadline(time.Now().Add(timeout))
	}
	if err := secured.HandshakeContext(c.ctx); err != nil {
		return "", err
	}
	raw.SetDeadline(time.Time{})
	if err := c.use(secured); err != nil {
		return "", err
	}
	if peers := secured.ConnectionState().PeerCertificates; len(peers) > 0 {
		return Fingerprint(peers[0].Raw), nil
	}
	return "", nil
}

func verify(s tls.ConnectionState, expected string, server bool) error {
	if len(s.PeerCertificates) == 0 {
		if server {
			return nil
		}
		return errors.New("no certificate")
	}
	peer := s.PeerCertificates[0]
	if now := time.Now(); now.Before(peer.NotBefore) || now.After(peer.NotAfter) {
		return errors.New("the certificate isn't valid now")
	}
	if err := peer.CheckSignature(peer.SignatureAlgorithm, peer.RawTBSCertificate, peer.Signature); err != nil {
		return err
	}
	if expected != "" && !strings.EqualFold(Fingerprint(peer.Raw), expected) {
		return errors.New("a different device answered")
	}
	return nil
}

func Fingerprint(certificate []byte) string {
	sum := sha256.Sum256(certificate)
	return strings.ToUpper(hex.EncodeToString(sum[:]))
}

func (c *Conn) Read(b []byte) (int, error) {
	n, timeout, err := c.current()
	if err != nil {
		return 0, err
	}
	var deadline time.Time
	if timeout > 0 {
		deadline = time.Now().Add(timeout)
	}
	if err := n.SetReadDeadline(deadline); err != nil {
		return 0, err
	}
	return n.Read(b)
}

func (c *Conn) Write(b []byte) (int, error) {
	n, _, err := c.current()
	if err != nil {
		return 0, err
	}
	return n.Write(b)
}

func (c *Conn) Address(remote bool) string {
	n, _, err := c.current()
	if err != nil {
		return ""
	}
	a := n.LocalAddr()
	if remote {
		a = n.RemoteAddr()
	}
	tcp, _ := a.(*net.TCPAddr)
	if tcp == nil || tcp.IP.To4() == nil {
		return ""
	}
	return tcp.IP.To4().String()
}

func (c *Conn) Close() error {
	c.cancel()
	c.mu.Lock()
	n := c.c
	c.mu.Unlock()
	if n == nil {
		return nil
	}
	if t, ok := n.(*tls.Conn); ok {
		go func() {
			t.SetWriteDeadline(time.Now().Add(time.Second))
			t.Close()
		}()
		return t.NetConn().SetReadDeadline(time.Now())
	}
	return n.Close()
}

type Listener struct{ ln net.Listener }

func Listen(address string) (*Listener, error) {
	ln, err := net.Listen("tcp4", address)
	if err != nil {
		return nil, err
	}
	return &Listener{ln}, nil
}

func (l *Listener) Port() int { return l.ln.Addr().(*net.TCPAddr).Port }

func (l *Listener) Close() error { return l.ln.Close() }

func (l *Listener) Accept() (*Conn, error) {
	raw, err := l.ln.Accept()
	if err != nil {
		return nil, err
	}
	c := NewConn()
	return c, c.use(raw)
}
