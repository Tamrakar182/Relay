//go:build !relay_no_tailcat

package main

/*
#include <stdint.h>
*/
import "C"

import (
	"context"
	"encoding/json"
	"unsafe"

	"github.com/tamrakar/relay/native/relaynet/coordination"
	"github.com/tamrakar/relay/native/relaynet/coordination/tailcatlink"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

type tailcatListener struct {
	*tailcatlink.Listener
	in   chan coordination.Channel
	done chan struct{}
}

func (l tailcatListener) accept(ctx context.Context) (coordination.Channel, identity.DeviceID, error) {
	select {
	case ch := <-l.in:
		return ch, "", nil
	case <-ctx.Done():
		return nil, "", ctx.Err()
	case <-l.done:
		return nil, "", fail.New(fail.Closed, "listener closed")
	}
}

// rn_tailcat_listen starts account-free coordination. saved is the output of an
// earlier rn_tailcat_save, or empty for a new address.
//
//export rn_tailcat_listen
func rn_tailcat_listen(ctx C.int64_t, saved unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	var s tailcatlink.Saved
	if n > 0 && json.Unmarshal(view(saved, n), &s) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	tl, err := tailcatlink.Listen(c, tailcatlink.Config{NodeKey: s.NodeKey, PSK: s.PSK, Region: s.Region})
	if err != nil {
		return code(err)
	}
	l := tailcatListener{tl, make(chan coordination.Channel), make(chan struct{})}
	stop := make(chan struct{})
	go func() {
		defer close(l.done)
		defer close(stop)
		for {
			ch, err := tl.Accept()
			if err != nil {
				return
			}
			go func() {
				select {
				case l.in <- ch:
				case <-stop:
					ch.Close()
				}
			}()
		}
	}()
	return put(l)
}

// rn_tailcat_address writes the listener's address, which is a secret.
//
//export rn_tailcat_address
func rn_tailcat_address(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	l, err := get[tailcatListener](h)
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(l.Address()))
}

// rn_tailcat_save writes the secret state that keeps the address stable.
//
//export rn_tailcat_save
func rn_tailcat_save(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	l, err := get[tailcatListener](h)
	if err != nil {
		return code(err)
	}
	s, err := l.Save()
	if err != nil {
		return code(err)
	}
	b, _ := json.Marshal(s)
	return fill(out, n, b)
}

//export rn_tailcat_dial
func rn_tailcat_dial(ctx C.int64_t, addr unsafe.Pointer, n C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	ch, err := tailcatlink.Dial(c, string(view(addr, n)), "")
	if err != nil {
		return code(err)
	}
	return put(&channelObj{ch, ""})
}
