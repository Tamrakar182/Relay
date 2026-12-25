//go:build linux && !android

package route

import "golang.org/x/sys/unix"

// Unprivileged since Linux 5.7 for sockets that aren't bound yet. On older
// kernels this fails, and so does the connection.
func bindSocket(fd uintptr, i Interface, _ bool) error {
	return unix.BindToDevice(int(fd), i.Name)
}

func windowsPhysical(string) bool { return false }
