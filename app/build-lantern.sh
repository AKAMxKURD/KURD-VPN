#!/usr/bin/env bash
# Build Lantern Radiance lanternd (GPL-3.0) for arm64+armv7 from pinned
# official source, novpn tag = SOCKS inbound instead of TUN.
# Args: $1=output jniLibs dir  $2=tmp dir  $3=go binary
set -euo pipefail
OUT="$1"; TMP="$2"; GO="$3"
PIN=12674b8132c03399555954910413d87444220487
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  ANDROID_NDK_HOME="$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
export ANDROID_NDK_HOME
echo "lantern: NDK=$ANDROID_NDK_HOME go=$($GO version)"
[ -n "$ANDROID_NDK_HOME" ] && [ -d "$ANDROID_NDK_HOME" ]
SRC="$TMP/radiance"
if [ ! -d "$SRC/.git" ]; then
  git clone --filter=blob:none https://github.com/getlantern/radiance.git "$SRC"
fi
git -C "$SRC" checkout -f "$PIN"
# DeviceID patch: daemon leaves it empty; app passes a stable per-install
# UUID via KURD_DEVICE_ID so config requests carry a real device id.
python3 - "$SRC/cmd/lanternd/lanternd.go" <<'PY'
import sys, pathlib
p = pathlib.Path(sys.argv[1]); s = p.read_text()
if "KURD_DEVICE_ID" not in s:
    anchor = "\t\tLogLevel:                 logLevel,\n"
    assert anchor in s, "lanternd patch anchor missing"
    s = s.replace(anchor, anchor +
        '\t\tDeviceID:                 os.Getenv("KURD_DEVICE_ID"),\n'
        '\t\tLocale:                   "fa-IR",\n'
        '\t\tTimeZone:                 "Asia/Tehran",\n', 1)
    p.write_text(s)
print("lantern: DeviceID patch ok")
PY
cd "$SRC"
export GOTOOLCHAIN=local GO111MODULE=on
export GOPATH="$TMP/gopath" GOMODCACHE="$TMP/gomodcache" GOCACHE="$TMP/gocache-lantern" HOME="$TMP"
TAGS="with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_acme,with_grpc,novpn"
NDKBIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
build() { # $1=GOARCH $2=clang-prefix $3=abi-dir
  mkdir -p "$OUT/$3"
  GOOS=android GOARCH="$1" CGO_ENABLED=1 \
  CC="$NDKBIN/$2-clang" CXX="$NDKBIN/$2-clang++" \
  CGO_CFLAGS="-O2 -fstack-protector-strong" \
  CGO_CXXFLAGS="-O2 -fstack-protector-strong" \
  CGO_LDFLAGS="-O2 -static-libstdc++ -Wl,--exclude-libs,libc++_static.a:libc++abi.a" \
  "$GO" build -trimpath -tags "$TAGS" \
    -ldflags="-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384 -X github.com/getlantern/radiance/common.Version=9.0.29 -X github.com/getlantern/radiance/common.Commit=12674b8" \
    -o "$OUT/$3/liblanternd.so" ./cmd/lanternd
  ls -lh "$OUT/$3/liblanternd.so"
}
build arm64 aarch64-linux-android23 arm64-v8a
GOARM=7 build arm armv7a-linux-androideabi23 armeabi-v7a
