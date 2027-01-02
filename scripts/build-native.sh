#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=$root/transport/relaynet/native
jni=$root/transport/relaynet/src/androidMain/jniLibs
min_api=26

build() {
  local target=$1 file=librelaynet.so dir=$out/$1
  local mode=c-shared jni_tag=relay_jni
  [[ $target != ios-* ]] || { mode=c-archive; jni_tag=relay_local; }
  local flags=(-tags "$jni_tag $("$root/scripts/tailscale-tags.sh")" -buildmode=$mode -trimpath)
  local ld='-s -w -buildid='
  case $target in
    macos-arm64)
      local jh=${JAVA_HOME:-$(/usr/libexec/java_home)}
      export GOOS=darwin GOARCH=arm64 CGO_CFLAGS="-O2 -I$jh/include -I$jh/include/darwin"
      export MACOSX_DEPLOYMENT_TARGET=13.0
      file=librelaynet.dylib ;;
    ios-arm64|ios-simulator-arm64)
      local sdk=iphoneos triple=arm64-apple-ios15.0
      [[ $target == ios-arm64 ]] || { sdk=iphonesimulator; triple+=-simulator; }
      export GOOS=ios GOARCH=arm64 CGO_CFLAGS="-O2"
      CC="$(xcrun --sdk $sdk -f clang) -target $triple -isysroot $(xcrun --sdk $sdk --show-sdk-path)"; export CC
      file=librelaynet.a ;;
    linux-x86_64)
      local jh=${JAVA_HOME:?set JAVA_HOME}
      export GOOS=linux GOARCH=amd64 CGO_CFLAGS="-O2 -I$jh/include -I$jh/include/linux" ;;
    windows-x86_64)
      local jh=${JAVA_HOME:?set JAVA_HOME}
      export GOOS=windows GOARCH=amd64 CGO_CFLAGS="-O2 -I$jh/include -I$jh/include/win32"
      file=relaynet.dll ;;
    android-arm64|android-x86_64)
      local sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
      local ndk=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/28.* | sort -V | tail -1)}
      local bin; bin=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
      if [[ $target == android-arm64 ]]; then
        dir=$jni/arm64-v8a
        export GOARCH=arm64 CC="$bin/aarch64-linux-android$min_api-clang"
      else
        dir=$jni/x86_64
        export GOARCH=amd64 CC="$bin/x86_64-linux-android$min_api-clang"
      fi
      export GOOS=android CGO_CFLAGS="-O2"
      ld+=' -checklinkname=0'
      ld+=' -extldflags=-Wl,-z,max-page-size=16384,-soname,librelaynet.so' ;;
    *) echo "unknown target: $target" >&2; exit 2 ;;
  esac
  export CGO_ENABLED=1
  mkdir -p "$dir"
  (cd "$root/native/relaynet" && go build "${flags[@]}" -ldflags "$ld" -o "$dir/$file" ./bindings)
  [[ $target == ios-* ]] || rm -f "$dir"/*.h
  echo "$target: $(du -h "$dir/$file" | cut -f1)"
}

[[ $# -gt 0 ]] || { echo "usage: $0 <target>..." >&2; exit 2; }
for t in "$@"; do (build "$t"); done
