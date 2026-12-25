package route

import (
	"fmt"

	"golang.org/x/sys/unix"
)

func bindSocket(fd uintptr, i Interface, v6 bool) error {
	level, opt := unix.IPPROTO_IP, unix.IP_BOUND_IF
	if v6 {
		level, opt = unix.IPPROTO_IPV6, unix.IPV6_BOUND_IF
	}
	if err := unix.SetsockoptInt(int(fd), level, opt, i.Index); err != nil {
		return err
	}
	// Read it back: a silently ignored option would mean an unbound socket.
	got, err := unix.GetsockoptInt(int(fd), level, opt)
	if err != nil {
		return err
	}
	if got != i.Index {
		return fmt.Errorf("socket bound to interface %d, want %d", got, i.Index)
	}
	return nil
}

func windowsPhysical(string) bool { return false }
