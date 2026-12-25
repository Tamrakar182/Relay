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

// Builds without Tailcat keep the same symbols, so the JNI layer still links.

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
