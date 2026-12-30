package route

import (
	"math/bits"
	"unsafe"

	"golang.org/x/sys/windows"
)

func bindSocket(fd uintptr, i Interface, v6 bool) error {
	const unicastIF = 31
	if v6 {
		return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IPV6, unicastIF, i.Index)
	}
	ix := int(int32(bits.ReverseBytes32(uint32(i.Index))))
	return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IP, unicastIF, ix)
}

func windowsPhysical(name string) bool {
	_, ok := windowsAdapter(name)
	return ok
}

func systemMedium(name string) Medium {
	m, _ := windowsAdapter(name)
	return m
}

func windowsAdapter(name string) (Medium, bool) {
	const flags = windows.GAA_FLAG_SKIP_ANYCAST | windows.GAA_FLAG_SKIP_MULTICAST | windows.GAA_FLAG_SKIP_DNS_SERVER
	size := uint32(32 << 10)
	for range 3 {
		buf := make([]byte, size)
		first := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0]))
		err := windows.GetAdaptersAddresses(windows.AF_UNSPEC, flags, 0, first, &size)
		if err == windows.ERROR_BUFFER_OVERFLOW {
			continue
		}
		if err != nil {
			return "", false
		}
		for a := first; a != nil; a = a.Next {
			if windows.UTF16PtrToString(a.FriendlyName) != name {
				continue
			}
			if a.IfType != windows.IF_TYPE_ETHERNET_CSMACD && a.IfType != windows.IF_TYPE_IEEE80211 {
				return "", false
			}
			medium := Cable
			if a.IfType == windows.IF_TYPE_IEEE80211 {
				medium = WiFi
			}
			var row windows.MibIfRow2
			row.InterfaceIndex = a.IfIndex
			if windows.GetIfEntry2Ex(windows.MibIfEntryNormal, &row) != nil {
				return "", false
			}
			const hardware, connector = 1 << 0, 1 << 2
			return medium, row.InterfaceAndOperStatusFlags&(hardware|connector) == hardware|connector
		}
		return "", false
	}
	return "", false
}
