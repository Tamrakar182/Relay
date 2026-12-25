package route

/*
#cgo LDFLAGS: -landroid
#include <android/multinetwork.h>
#include <errno.h>

static int relay_bind(uint64_t net, int fd) {
	return android_setsocknetwork((net_handle_t)net, fd) == 0 ? 0 : errno;
}
*/
import "C"

import (
	"errors"
	"syscall"
)

// Under a VPN that apps may not bypass the system denies this with EPERM. That
// is the user's or administrator's choice: see routed for what happens then.
func bindSocket(fd uintptr, i Interface, _ bool) error {
	if i.NetworkHandle == 0 {
		return errors.New("interface has no Android network handle")
	}
	if e := C.relay_bind(C.uint64_t(i.NetworkHandle), C.int(fd)); e != 0 {
		return syscall.Errno(e)
	}
	return nil
}

func windowsPhysical(string) bool { return false }
