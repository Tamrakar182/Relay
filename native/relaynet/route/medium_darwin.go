//go:build !ios

package route

/*
#cgo LDFLAGS: -framework CoreFoundation -framework SystemConfiguration
#include <stdlib.h>
#include <SystemConfiguration/SystemConfiguration.h>

static int relay_medium(const char *name) {
	int found = 0;
	CFStringRef want = CFStringCreateWithCString(NULL, name, kCFStringEncodingUTF8);
	if (!want) return 0;
	CFArrayRef all = SCNetworkInterfaceCopyAll();
	for (CFIndex i = 0; all && i < CFArrayGetCount(all); i++) {
		SCNetworkInterfaceRef one = (SCNetworkInterfaceRef)CFArrayGetValueAtIndex(all, i);
		CFStringRef bsd = SCNetworkInterfaceGetBSDName(one);
		if (!bsd || !CFEqual(bsd, want)) continue;
		CFStringRef type = SCNetworkInterfaceGetInterfaceType(one);
		if (!type) break;
		if (CFEqual(type, kSCNetworkInterfaceTypeIEEE80211)) found = 1;
		else if (CFEqual(type, kSCNetworkInterfaceTypeEthernet)) found = 2;
		break;
	}
	if (all) CFRelease(all);
	CFRelease(want);
	return found;
}
*/
import "C"

import "unsafe"

func systemMedium(name string) Medium {
	c := C.CString(name)
	defer C.free(unsafe.Pointer(c))
	switch C.relay_medium(c) {
	case 1:
		return WiFi
	case 2:
		return Cable
	}
	return ""
}
