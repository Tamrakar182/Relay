//go:build linux && !android

package route

import (
	"os"
	"path/filepath"
	"strings"

	"golang.org/x/sys/unix"
)

func bindSocket(fd uintptr, i Interface, _ bool) error {
	return unix.BindToDevice(int(fd), i.Name)
}

func windowsPhysical(string) bool { return false }

func systemMedium(name string) Medium {
	if _, err := os.Stat(filepath.Join("/sys/class/net", name, "wireless")); err == nil || strings.HasPrefix(name, "wl") {
		return WiFi
	}
	if strings.HasPrefix(name, "en") || strings.HasPrefix(name, "eth") {
		return Cable
	}
	return ""
}
