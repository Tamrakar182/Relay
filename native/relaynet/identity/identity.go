// Package identity holds a device's Ed25519 key and derives from it the device
// ID and the mutually authenticated TLS configuration used by QUIC.
package identity

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base32"
	"math/big"
	"strings"
	"time"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

// ALPN is the application protocol negotiated in TLS.
const ALPN = "relay/1"

// DeviceID is the lowercase unpadded base32 SHA-256 of the Ed25519 public key.
type DeviceID string

var enc = base32.StdEncoding.WithPadding(base32.NoPadding)

// IDFor returns the device ID of a public key.
func IDFor(pub ed25519.PublicKey) DeviceID {
	sum := sha256.Sum256(pub)
	return DeviceID(strings.ToLower(enc.EncodeToString(sum[:])))
}

// ParseID validates the textual form of a device ID.
func ParseID(s string) (DeviceID, error) {
	b, err := enc.DecodeString(strings.ToUpper(s))
	if err != nil || len(b) != sha256.Size || strings.ToLower(s) != s {
		return "", fail.New(fail.InvalidArgument, "malformed device ID")
	}
	return DeviceID(s), nil
}

// Identity is a device's long-term key pair.
type Identity struct {
	priv ed25519.PrivateKey
	cert tls.Certificate
	id   DeviceID
}

// Generate creates a new random identity.
func Generate() (*Identity, error) {
	seed := make([]byte, ed25519.SeedSize)
	if _, err := rand.Read(seed); err != nil {
		return nil, err
	}
	return FromSeed(seed)
}

// FromSeed restores an identity from its 32-byte secret seed.
func FromSeed(seed []byte) (*Identity, error) {
	if len(seed) != ed25519.SeedSize {
		return nil, fail.New(fail.InvalidArgument, "identity seed must be 32 bytes")
	}
	priv := ed25519.NewKeyFromSeed(seed)
	pub := priv.Public().(ed25519.PublicKey)
	id := IDFor(pub)
	// The certificate only carries the key: peers pin the key and ignore
	// names and dates, so a wrong device clock can't break a connection.
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: "relay"},
		NotBefore:    time.Unix(0, 0),
		NotAfter:     time.Date(9999, 12, 31, 0, 0, 0, 0, time.UTC),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth, x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, pub, priv)
	if err != nil {
		return nil, err
	}
	return &Identity{
		priv: priv, id: id,
		cert: tls.Certificate{Certificate: [][]byte{der}, PrivateKey: priv},
	}, nil
}

func (i *Identity) ID() DeviceID { return i.id }

// Seed returns the secret seed, for storage in the platform's secure store.
func (i *Identity) Seed() []byte { return i.priv.Seed() }

// TLS returns a configuration for either end of a connection that only
// completes with the device identified by peer.
//
// InsecureSkipVerify turns off web PKI checks, which have no meaning for
// self-signed device keys. VerifyConnection replaces them: TLS 1.3 proves the
// peer holds the certificate's private key, and we require that key to be the
// paired one. It runs on every handshake; resumption is disabled.
func (i *Identity) TLS(peer DeviceID) *tls.Config {
	return i.TLSFor(func(id DeviceID) bool { return peer != "" && id == peer })
}

// TLSFor is like TLS, but asks allow about the device that connected.
func (i *Identity) TLSFor(allow func(DeviceID) bool) *tls.Config {
	return &tls.Config{
		Certificates:           []tls.Certificate{i.cert},
		MinVersion:             tls.VersionTLS13,
		NextProtos:             []string{ALPN},
		ClientAuth:             tls.RequireAnyClientCert,
		InsecureSkipVerify:     true,
		SessionTicketsDisabled: true,
		VerifyConnection: func(cs tls.ConnectionState) error {
			return verifyPeer(cs, allow)
		},
	}
}

func verifyPeer(cs tls.ConnectionState, allow func(DeviceID) bool) error {
	if len(cs.PeerCertificates) != 1 {
		return fail.New(fail.AuthenticationFailed, "peer must present exactly one certificate")
	}
	pub, ok := cs.PeerCertificates[0].PublicKey.(ed25519.PublicKey)
	if !ok {
		return fail.New(fail.AuthenticationFailed, "peer key is not Ed25519")
	}
	if !allow(IDFor(pub)) {
		return fail.New(fail.AuthenticationFailed, "peer is not the paired device")
	}
	return nil
}
