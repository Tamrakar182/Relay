//go:build relay_local

package main

/*
#include <stdint.h>
*/
import "C"

import (
	"errors"
	"io"
	"net"
	"os"
	"strconv"
	"time"
	"unsafe"

	"github.com/tamrakar/relay/native/relaynet/local"
)

const (
	localFailed  = -1
	localEnded   = -2
	localTimeout = -3
)

func localError(err error) C.int64_t {
	switch {
	case errors.Is(err, io.EOF):
		return localEnded
	case errors.Is(err, os.ErrDeadlineExceeded):
		return localTimeout
	}
	return localFailed
}

func localResult(p unsafe.Pointer, n C.int64_t, b []byte, err error) C.int64_t {
	if err != nil {
		return localError(err)
	}
	return fill(p, n, b)
}

func hostPort(host []byte, port C.int64_t) string {
	return net.JoinHostPort(string(host), strconv.Itoa(int(port)))
}

//export rn_local_listen
func rn_local_listen(host unsafe.Pointer, n C.int64_t, port C.int64_t) C.int64_t {
	l, err := local.Listen(hostPort(view(host, n), port))
	if err != nil {
		return localError(err)
	}
	return put(l)
}

//export rn_local_port
func rn_local_port(h C.int64_t) C.int64_t {
	l, err := get[*local.Listener](h)
	if err != nil {
		return localFailed
	}
	return C.int64_t(l.Port())
}

//export rn_local_accept
func rn_local_accept(h C.int64_t) C.int64_t {
	l, err := get[*local.Listener](h)
	if err != nil {
		return localFailed
	}
	c, err := l.Accept()
	if err != nil {
		return localError(err)
	}
	return put(c)
}

//export rn_local_conn_new
func rn_local_conn_new() C.int64_t { return put(local.NewConn()) }

//export rn_local_connect
func rn_local_connect(h C.int64_t, host unsafe.Pointer, n C.int64_t, port, timeoutMs C.int64_t) C.int64_t {
	c, err := get[*local.Conn](h)
	if err == nil {
		err = c.Connect(hostPort(view(host, n), port), time.Duration(timeoutMs)*time.Millisecond)
	}
	if err != nil {
		return localError(err)
	}
	return 0
}

//export rn_local_timeout
func rn_local_timeout(h C.int64_t, timeoutMs C.int64_t) {
	if c, err := get[*local.Conn](h); err == nil {
		c.SetReadTimeout(time.Duration(timeoutMs) * time.Millisecond)
	}
}

//export rn_local_secure
func rn_local_secure(h C.int64_t, key unsafe.Pointer, keySize C.int64_t, certificate unsafe.Pointer, certificateSize C.int64_t, expected unsafe.Pointer, expectedSize C.int64_t, server C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*local.Conn](h)
	if err != nil {
		return localFailed
	}
	private := append([]byte(nil), view(key, keySize)...)
	shown := append([]byte(nil), view(certificate, certificateSize)...)
	peer, err := c.Secure(private, shown, string(view(expected, expectedSize)), server != 0)
	return localResult(out, n, []byte(peer), err)
}

//export rn_local_address
func rn_local_address(h C.int64_t, remote C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*local.Conn](h)
	if err != nil {
		return localFailed
	}
	return fill(out, n, []byte(c.Address(remote != 0)))
}

//export rn_local_read
func rn_local_read(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*local.Conn](h)
	if err != nil {
		return localFailed
	}
	got, err := c.Read(view(p, n))
	if got > 0 {
		return C.int64_t(got)
	}
	if err != nil {
		return localError(err)
	}
	return 0
}

//export rn_local_write
func rn_local_write(h C.int64_t, p unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*local.Conn](h)
	if err != nil {
		return localFailed
	}
	if _, err := c.Write(view(p, n)); err != nil {
		return localError(err)
	}
	return 0
}

//export rn_local_identity
func rn_local_identity(key unsafe.Pointer, keySize C.int64_t, certificate unsafe.Pointer, certificateSize C.int64_t, sizes unsafe.Pointer) C.int64_t {
	k, c, err := local.NewIdentity()
	if err != nil || len(k) > int(keySize) || len(c) > int(certificateSize) {
		return localFailed
	}
	fill(key, keySize, k)
	fill(certificate, certificateSize, c)
	*(*[2]C.int64_t)(sizes) = [2]C.int64_t{C.int64_t(len(k)), C.int64_t(len(c))}
	return 0
}

//export rn_local_p256
func rn_local_p256(private unsafe.Pointer, public unsafe.Pointer) C.int64_t {
	mine, shown, err := local.NewP256()
	if err != nil {
		return localFailed
	}
	fill(private, 32, mine)
	fill(public, 64, shown)
	return 0
}

//export rn_local_agree
func rn_local_agree(private unsafe.Pointer, public unsafe.Pointer, out unsafe.Pointer) C.int64_t {
	secret, err := local.Agree(view(private, 32), view(public, 64))
	return localResult(out, 32, secret, err)
}

//export rn_local_sign
func rn_local_sign(private unsafe.Pointer, message unsafe.Pointer, n C.int64_t, out unsafe.Pointer) C.int64_t {
	proof, err := local.Sign(view(private, 32), view(message, n))
	return localResult(out, 64, proof, err)
}

//export rn_local_open_gcm
func rn_local_open_gcm(key unsafe.Pointer, keySize C.int64_t, nonce unsafe.Pointer, nonceSize C.int64_t, sealed unsafe.Pointer, sealedSize C.int64_t, about unsafe.Pointer, aboutSize C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	plain, err := local.OpenGCM(view(key, keySize), view(nonce, nonceSize), view(sealed, sealedSize), view(about, aboutSize))
	return localResult(out, n, plain, err)
}
