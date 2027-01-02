package local

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"errors"
	"io"
	"math/big"
	"os"
	"strconv"
	"testing"
	"time"
)

type identity struct{ key, certificate []byte }

func newIdentity(t *testing.T) identity {
	t.Helper()
	key, certificate, err := NewIdentity()
	if err != nil {
		t.Fatal(err)
	}
	return identity{key, certificate}
}

func pair(t *testing.T) (client, server *Conn) {
	t.Helper()
	l, err := Listen("127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	client = NewConn()
	if err := client.Connect("127.0.0.1:"+strconv.Itoa(l.Port()), time.Second); err != nil {
		t.Fatal(err)
	}
	server, err = l.Accept()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { client.Close(); server.Close() })
	client.SetReadTimeout(5 * time.Second)
	server.SetReadTimeout(5 * time.Second)
	return client, server
}

func TestSecuredConnectionsKnowEachOther(t *testing.T) {
	a, b := newIdentity(t), newIdentity(t)
	client, server := pair(t)
	seen := make(chan string, 1)
	go func() {
		peer, err := server.Secure(b.key, b.certificate, "", true)
		if err != nil {
			t.Error(err)
		}
		seen <- peer
	}()
	peer, err := client.Secure(a.key, a.certificate, Fingerprint(b.certificate), false)
	if err != nil || peer != Fingerprint(b.certificate) {
		t.Fatal(peer, err)
	}
	if got := <-seen; got != Fingerprint(a.certificate) {
		t.Fatal(got)
	}
	client.SetReadTimeout(50 * time.Millisecond)
	if _, err := client.Read(make([]byte, 1)); !errors.Is(err, os.ErrDeadlineExceeded) {
		t.Fatal(err)
	}
	client.SetReadTimeout(5 * time.Second)
	sent := bytes.Repeat([]byte("relay"), 100_000)
	go func() {
		server.Write(sent)
		server.Close()
	}()
	got, err := io.ReadAll(client)
	if err != nil || !bytes.Equal(got, sent) {
		t.Fatal(len(got), err)
	}
}

func TestAnotherDeviceIsRefused(t *testing.T) {
	a, b := newIdentity(t), newIdentity(t)
	client, server := pair(t)
	go server.Secure(b.key, b.certificate, "", true)
	if _, err := client.Secure(a.key, a.certificate, Fingerprint(a.certificate), false); err == nil {
		t.Fatal("accepted the wrong device")
	}
}

func TestClosingStopsAReadAndADial(t *testing.T) {
	client, _ := pair(t)
	done := make(chan error, 1)
	go func() {
		_, err := client.Read(make([]byte, 1))
		done <- err
	}()
	time.Sleep(20 * time.Millisecond)
	client.Close()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("read something")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("still reading")
	}
	closed := NewConn()
	closed.Close()
	if closed.Connect("127.0.0.1:9", time.Second) == nil {
		t.Fatal("connected after closing")
	}
}

func TestKeysAgreeAndSign(t *testing.T) {
	a, x, err := NewP256()
	if err != nil {
		t.Fatal(err)
	}
	b, y, _ := NewP256()
	one, err := Agree(a, y)
	two, _ := Agree(b, x)
	if err != nil || len(one) != 32 || !bytes.Equal(one, two) {
		t.Fatal(err)
	}
	if _, err := Agree(a, make([]byte, 64)); err == nil {
		t.Fatal("accepted a point that isn't on the curve")
	}
	proof, err := Sign(a, []byte("hello"))
	if err != nil {
		t.Fatal(err)
	}
	public, err := ecdsa.ParseUncompressedPublicKey(elliptic.P256(), append([]byte{4}, x...))
	sum := sha256.Sum256([]byte("hello"))
	if err != nil || !ecdsa.Verify(public, sum[:], new(big.Int).SetBytes(proof[:32]), new(big.Int).SetBytes(proof[32:])) {
		t.Fatal("bad signature", err)
	}
}
