//go:build !relay_no_tailcat

package main

/*
#include <stdint.h>
*/
import "C"

import (
	"encoding/json"
	"unsafe"

	"github.com/tamrakar/relay/native/relaynet/coordination/tailscalelink"
	"github.com/tamrakar/relay/native/relaynet/fail"
	"github.com/tamrakar/relay/native/relaynet/identity"
)

//export rn_tailscale_start
func rn_tailscale_start(config unsafe.Pointer, n C.int64_t) C.int64_t {
	var cfg tailscalelink.Config
	if json.Unmarshal(view(config, n), &cfg) != nil {
		return -C.int64_t(fail.InvalidArgument)
	}
	cfg.Interfaces = provider()
	node, err := tailscalelink.Start(cfg)
	if err != nil {
		return code(err)
	}
	return put(node)
}

//export rn_tailscale_wait
func rn_tailscale_wait(ctx, h, seen C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	node, err := get[*tailscalelink.Node](h)
	if err != nil {
		return code(err)
	}
	v, err := node.Wait(c, int64(seen))
	if err != nil {
		return code(err)
	}
	return C.int64_t(v)
}

//export rn_tailscale_status
func rn_tailscale_status(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	node, err := get[*tailscalelink.Node](h)
	if err != nil {
		return code(err)
	}
	b, _ := json.Marshal(node.Status())
	return fill(out, n, b)
}

//export rn_tailscale_save
func rn_tailscale_save(h C.int64_t, out unsafe.Pointer, n C.int64_t) C.int64_t {
	node, err := get[*tailscalelink.Node](h)
	if err != nil {
		return code(err)
	}
	s, err := node.Save()
	if err != nil {
		return code(err)
	}
	return fill(out, n, []byte(s))
}

//export rn_tailscale_listen
func rn_tailscale_listen(h, id C.int64_t) C.int64_t {
	node, err := get[*tailscalelink.Node](h)
	if err != nil {
		return code(err)
	}
	ident, err := get[*identity.Identity](id)
	if err != nil {
		return code(err)
	}
	al := &allowList{}
	l, err := node.Listen(ident, al.has)
	if err != nil {
		return code(err)
	}
	return put(tcpListener{l, al})
}

//export rn_tailscale_dial
func rn_tailscale_dial(ctx, h, id C.int64_t, addr unsafe.Pointer, an C.int64_t, peer unsafe.Pointer, pn C.int64_t) C.int64_t {
	c, err := get[*ctxObj](ctx)
	if err != nil {
		return code(err)
	}
	node, err := get[*tailscalelink.Node](h)
	if err != nil {
		return code(err)
	}
	ident, err := get[*identity.Identity](id)
	if err != nil {
		return code(err)
	}
	pid, err := identity.ParseID(string(view(peer, pn)))
	if err != nil {
		return code(err)
	}
	ch, err := node.Dial(c, ident, string(view(addr, an)), pid)
	if err != nil {
		return code(err)
	}
	return put(&channelObj{ch, pid})
}
