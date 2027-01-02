import json
import plistlib
import re
import sys
from datetime import date
from pathlib import Path

REPOSITORY = "https://github.com/Tamrakar182/Relay"

ipa = Path(sys.argv[1])
info = plistlib.loads(Path(sys.argv[2]).read_bytes())
version = info["CFBundleShortVersionString"]
changelog = Path("CHANGELOG.md").read_text()
section = re.search(rf"^## {re.escape(version)}\n(.*?)(?=^## |\Z)", changelog, re.M | re.S)
if not section:
    sys.exit(f"CHANGELOG.md has nothing about {version}.")

source = {
    "name": "Relay",
    "identifier": "np.com.manjultamrakar.relay.source",
    "website": REPOSITORY,
    "apps": [
        {
            "name": "Relay",
            "bundleIdentifier": info["CFBundleIdentifier"],
            "developerName": "Manjul Tamrakar",
            "subtitle": "Send files and text straight between your devices.",
            "localizedDescription": "Send files, photos and text from one device to another over your network, without uploading them. "
            "Works with Relay on Android and the Mac, and with LocalSend and Quick Share.",
            "iconURL": "https://raw.githubusercontent.com/Tamrakar182/Relay/main/docs/images/icon.png",
            "tintColor": "#D9480F",
            "category": "utilities",
            "versions": [
                {
                    "version": version,
                    "buildVersion": info["CFBundleVersion"],
                    "date": date.today().isoformat(),
                    "localizedDescription": section[1].strip(),
                    "downloadURL": f"{REPOSITORY}/releases/download/v{version}/{ipa.name}",
                    "size": ipa.stat().st_size,
                    "minOSVersion": info["MinimumOSVersion"],
                }
            ],
            "appPermissions": {
                "entitlements": [],
                "privacy": {key: value for key, value in info.items() if re.fullmatch(r"NS\w+UsageDescription", key)},
            },
        }
    ],
}
print(json.dumps(source, indent=2, ensure_ascii=False))
