#!/usr/bin/env python3
"""Lists the libraries inside Relay's programs, with their licenses.

    scripts/licenses.py

Run it after changing dependencies. Writes files/licenses.json in the app's
resources, which its Licenses screen shows, and apps/THIRD_PARTY_LICENSES.txt,
which goes with the command-line programs and the SDK. Needs JAVA_HOME and Go, and the
Internet for license files that aren't cached.
"""
import json, os, re, subprocess, sys, tempfile, urllib.request, zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "apps/relay/shared/src/commonMain/composeResources/files/licenses.json"
NOTICES = ROOT / "apps/THIRD_PARTY_LICENSES.txt"
CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"
REPOS = ["https://repo1.maven.org/maven2", "https://dl.google.com/dl/android/maven2"]
APACHE = "Apache-2.0"
# For libraries that don't include their license.
LICENSE_FILES = {"io.modelcontextprotocol": "https://raw.githubusercontent.com/modelcontextprotocol/kotlin-sdk/{}/LICENSE"}

INIT = """
if (gradle.parent == null) gradle.rootProject {
  for ((path, conf) in listOf(":apps:relay:desktop" to "runtimeClasspath", ":apps:relay:android" to "releaseRuntimeClasspath", ":apps:cli" to "runtimeClasspath", ":apps:mcp" to "runtimeClasspath")) project(path) {
    tasks.register("listLibraries") {
      doLast {
        val c = configurations.getByName(conf)
        val files = c.incoming.artifactView { isLenient = true }.artifacts.associate { it.id.componentIdentifier to it.file }
        for (i in c.incoming.resolutionResult.allComponents.map { it.id }) if (i is org.gradle.api.artifacts.component.ModuleComponentIdentifier) println("LIB ${i.group}:${i.module}:${i.version}\\t${files[i] ?: ""}")
      }
    }
  }
}
"""


def fetch(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "license-list"}), timeout=30) as r:
        return r.read().decode("utf-8", "replace")


def pom(g, a, v):
    for f in (CACHE / g / a / v).glob("*/*.pom"):
        return ET.fromstring(f.read_bytes())
    for r in REPOS:
        try:
            return ET.fromstring(fetch(f"{r}/{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom"))
        except OSError:
            pass
    return None


def pom_license(g, a, v):
    """The license a POM names, or that its parents do."""
    ns = "{http://maven.apache.org/POM/4.0.0}"
    for _ in range(6):
        p = pom(g, a, v)
        if p is None:
            return None
        names = [n.text.strip() for n in p.iter() if n.tag.endswith("name") and n in [c for l in p.iter() if l.tag.endswith("license") for c in l] and n.text]
        if names:
            return spdx_name(" / ".join(names))
        parent = p.find(ns + "parent")
        if parent is None:
            return None
        g, a, v = (parent.find(ns + t).text.strip() for t in ("groupId", "artifactId", "version"))


def spdx_name(n):
    if re.search(r"apache", n, re.I):
        return APACHE
    if re.search(r"\bMIT\b", n):
        return "MIT"
    return n


def spdx_text(t):
    t = re.sub(r"\s+", " ", t)
    if "Apache License" in t and "Version 2.0" in t:
        return APACHE
    if "Mozilla Public License" in t:
        return "MPL-2.0"
    if "Permission is hereby granted, free of charge" in t:
        return "MIT"
    if "Permission to use, copy, modify, and" in t:
        return "ISC"
    if "Redistribution and use in source and binary forms" in t:
        return "BSD-3-Clause" if re.search(r"Neither the name|names? of (its|the) (contributors|copyright)", t) else "BSD-2-Clause"
    if "CC0 1.0 Universal" in t:
        return "CC0-1.0"
    if "This is free and unencumbered software" in t:
        return "Unlicense"
    return None


def jvm(*projects):
    with tempfile.NamedTemporaryFile("w", suffix=".init.gradle.kts") as f:
        f.write(INIT)
        f.flush()
        r = subprocess.run([ROOT / "gradlew", "-q", "--no-configuration-cache", "-I", f.name, *[f"{p}:listLibraries" for p in projects]], cwd=ROOT, text=True, capture_output=True)
    if r.returncode:
        sys.exit(r.stderr)
    # Files are the same everywhere, except that one project may not have them.
    return sorted(dict(sorted(l[4:].split("\t") for l in r.stdout.splitlines() if l.startswith("LIB "))).items())


def go():
    base = ROOT / "native/relaynet"
    found = {}
    for goos in ("darwin", "android"):
        r = subprocess.run(["go", "list", "-tags", "relay_jni", "-deps", "-f", "{{with .Module}}{{if not .Main}}{{.Path}}\t{{.Version}}\t{{.Dir}}{{end}}{{end}}", "./bindings"],
                           cwd=base, text=True, capture_output=True, env={**os.environ, "GOOS": goos, "GOARCH": "arm64", "CGO_ENABLED": "1"})
        if r.returncode:
            sys.exit(r.stderr)
        for l in filter(None, r.stdout.splitlines()):
            path, version, d = l.split("\t")
            found[path] = (version, Path(d))
    root = subprocess.run(["go", "env", "GOROOT", "GOVERSION"], text=True, capture_output=True, check=True).stdout.split()
    lib = Path(root[0])
    # Homebrew keeps the license one folder up.
    found["Go standard library"] = (root[1].removeprefix("go"), lib if (lib / "LICENSE").exists() else lib.parent)
    return found


def license_files(d):
    named = [f for f in sorted(d.iterdir()) if f.is_file() and re.match(r"(licen[cs]e|copying|notice|patents)", f.name, re.I)]
    return "\n\n".join(f.read_text("utf-8", "replace").strip() for f in named)


apache = fetch("https://www.apache.org/licenses/LICENSE-2.0.txt")
problems = []


def jvm_libraries(*projects):
    """(name, version, license, text, parts) for each; one entry for artifacts of a group that share all of that."""
    groups = {}
    for coord, file in jvm(*projects):
        g, a, v = coord.split(":")
        text = ""
        if file.endswith(".jar"):
            with zipfile.ZipFile(file) as z:
                for n in z.namelist():
                    if re.fullmatch(r"(META-INF/)?(LICENSE|NOTICE)(\.txt|\.md)?", n, re.I):
                        text += z.read(n).decode("utf-8", "replace").strip() + "\n\n"
        if not text and g in LICENSE_FILES:
            text = fetch(LICENSE_FILES[g].format(v))
        name = pom_license(g, a, v) or spdx_text(text)
        if name == APACHE and "Apache License" not in text:
            text = apache + ("\n\n" + text if text else "")
        if not name or not text:
            problems.append(f"{coord}: license {name}, text {'found' if text else 'missing'}")
        groups.setdefault((g, v, name, text), set()).add(a)
    return [(g if len(arts) > 1 else f"{g}:{min(arts)}", v, name, text, sorted(arts) if len(arts) > 1 else []) for (g, v, name, text), arts in groups.items()]


def go_libraries():
    found = []
    for path, (v, d) in go().items():
        text = license_files(d)
        name = spdx_text(text)
        if not name:
            problems.append(f"{path}: unknown license")
        found.append((path, v, name, text, None))
    return found


def clean(t):
    return t.replace("\r\n", "\n").strip()


def text_id(texts, t):
    t = clean(t)
    if t not in texts:
        texts.append(t)
    return texts.index(t)


native = go_libraries()
app = jvm_libraries(":apps:relay:desktop", ":apps:relay:android") + native
tools = jvm_libraries(":apps:cli", ":apps:mcp") + native
if problems:
    sys.exit("Look into these first:\n" + "\n".join(problems))

texts, libraries = [], []
for name, v, license, text, parts in app:
    libraries.append({"name": name, "version": v, "license": license, "text": text_id(texts, text), **({} if parts is None else {"parts": parts})})
skia = fetch("https://raw.githubusercontent.com/google/skia/main/LICENSE")
libraries.append({"name": "Skia", "version": "", "license": spdx_text(skia), "text": text_id(texts, skia), "note": "Draws the desktop app"})
ofl = (OUT.parent / "google_sans_flex_OFL.txt").read_text()
libraries.append({"name": "Google Sans Flex", "version": "", "license": "OFL-1.1", "text": text_id(texts, ofl), "note": "The app's font"})
libraries.sort(key=lambda l: l["name"].lower())
OUT.write_text(json.dumps({"libraries": libraries, "texts": texts}, ensure_ascii=False, indent=1) + "\n")
print(f"{len(libraries)} libraries, {len(texts)} texts, {OUT.stat().st_size // 1024} kB")

by_text = {}
for name, v, license, text, _ in tools:
    by_text.setdefault((license, clean(text)), set()).add(f"{name} {v}")
NOTICES.write_text("Relay's command-line programs and SDK include or use these libraries.\n" + "".join(
    f"\n{'=' * 78}\n" + "\n".join(sorted(names)) + f"\n\n{license}\n\n{text}\n"
    for (license, text), names in sorted(by_text.items(), key=lambda i: min(i[1]).lower())))
print(f"{len(tools)} libraries for the command-line programs")
