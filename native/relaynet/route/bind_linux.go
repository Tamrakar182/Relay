//go:build linux && !android

package route

import "golang.org/x/sys/unix"

func bindSocket(fd uintptr, i Interface, _ bool) error {
	return unix.BindToDevice(int(fd), i.Name)
}

func windowsPhysical(string) bool { return false }
