package route

import "strings"

func systemMedium(name string) Medium {
	if isMobileName("ios", name) {
		return Mobile
	}
	if strings.HasPrefix(name, "en") {
		return WiFi
	}
	return ""
}
