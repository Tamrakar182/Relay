//go:build relay_no_tailcat

package main

/*
#include <stdint.h>
*/
import "C"

import (
	"unsafe"

	"github.com/tamrakar/relay/native/relaynet/fail"
)

//export rn_tailcat_listen
func rn_tailcat_listen(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailcat_save
func rn_tailcat_save(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailcat_address
func rn_tailcat_address(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailcat_dial
func rn_tailcat_dial(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_start
func rn_tailscale_start(unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_wait
func rn_tailscale_wait(C.int64_t, C.int64_t, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_status
func rn_tailscale_status(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_save
func rn_tailscale_save(C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_listen
func rn_tailscale_listen(C.int64_t, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}

//export rn_tailscale_dial
func rn_tailscale_dial(C.int64_t, C.int64_t, C.int64_t, unsafe.Pointer, C.int64_t, unsafe.Pointer, C.int64_t) C.int64_t {
	return -C.int64_t(fail.CoordinationFailed)
}
