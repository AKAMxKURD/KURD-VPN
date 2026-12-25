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
# v6.7.0 root-cause fix: the IPC unix socket path is derived from
# settings.DataPathKey (ipc/socket_mobile.go). Starting IPC before the
# backend/settings are initialized made it try "/lantern.sock"
# (permission denied), the child died and the supervisor restarted it
# forever while the app waited. Fix both ways: (1) set runtime paths
# explicitly before IPC, (2) start IPC only AFTER NewLocalBackend +
# be.Start() + server.SetBackend(be).
if "KURD_IPC_ORDER" not in s:
    imp = '\t"github.com/getlantern/radiance/ipc"\n'
    assert imp in s, "lanternd import anchor missing"
    s = s.replace(imp, imp +
        '\t"github.com/getlantern/radiance/common/settings" // KURD_IPC_ORDER\n', 1)
    early = """\tserver := ipc.NewServer(nil, !common.IsMobile())
\tserver.SetOwnerSID(ownerSID)
\tif err := server.Start(); err != nil {
\t\treturn fmt.Errorf("failed to start IPC server: %w", err)
\t}
\tdefer server.Close()
"""
    assert early in s, "lanternd early IPC anchor missing"
    s = s.replace(early, """\t// KURD_IPC_ORDER: data path into settings BEFORE any IPC socket
\t// path is built, and IPC itself starts after the backend below.
\tif err := settings.SetRuntimePaths(dataPath, logPath); err != nil {
\t\treturn fmt.Errorf("set runtime paths: %w", err)
\t}
\tserver := ipc.NewServer(nil, !common.IsMobile())
\tserver.SetOwnerSID(ownerSID)
\tdefer server.Close()
""", 1)
    late = "\tbe.Start()\n\tserver.SetBackend(be)\n"
    assert late in s, "lanternd backend start anchor missing"
    s = s.replace(late, late + """\tif err := server.Start(); err != nil {
\t\treturn fmt.Errorf("failed to start IPC server: %w", err)
\t}
""", 1)
    p.write_text(s)
print("lantern: DeviceID + IPC order patch ok")
PY
# v6.7.1: config-new 400 root-cause hunt. Upstream fetcher discards the
# error body ("unexpected status code: 400"), so the server's real
# reason never reached the phone log. Include truncated body+origin.
python3 - "$SRC/config/fetcher.go" <<'PY2'
import sys, pathlib, re
p = pathlib.Path(sys.argv[1]); s = p.read_text()
if "KURD_ERR_BODY" not in s:
    pat = re.compile(r'fmt\.Errorf\("unexpected status code: %d", resp\.StatusCode\)')
    assert pat.search(s), "fetcher error anchor missing"
    s = pat.sub('fmt.Errorf("unexpected status code: %d origin=%q body=%.300s", resp.StatusCode, resp.Header.Get(common.OriginHeader), string(buf)) // KURD_ERR_BODY', s, count=1)
    # ensure bodyBytes/truncate exist: inspect send() scope
    print("fetcher patch applied; verify bodyBytes in scope")
    p.write_text(s)
PY2
python3 - "$SRC/cmd/lanternd/lanternd.go" <<'PY3'
import sys, pathlib
p = pathlib.Path(sys.argv[1]); s = p.read_text()
if "KURD_NO_USERMSG" not in s:
    s = s.replace("UserMessageCapabilities:  userMessageCapabilities(),",
        "UserMessageCapabilities:  wire.ClientCapabilities{}, // KURD_NO_USERMSG", 1)
    p.write_text(s)
print("lantern: user-messages disabled")
PY3
# v6.8.3 root cause: radiance IPC server enables ONLY unencrypted
# HTTP/2 (h2c prior-knowledge); our app IPC client speaks HTTP/1.1, so
# no connect/status request ever reached a handler (config fetched,
# then silence). Enable HTTP/1 on the same socket.
python3 - "$SRC/ipc/server.go" <<'PY4'
import sys, pathlib
p = pathlib.Path(sys.argv[1]); s = p.read_text()
if "KURD_HTTP1" not in s:
    anchor = "\tp.SetUnencryptedHTTP2(true)\n"
    assert anchor in s, "ipc protocols anchor missing"
    s = s.replace(anchor, anchor +
        "\tp.SetHTTP1(true) // KURD_HTTP1: app IPC client speaks HTTP/1.1\n", 1)
    p.write_text(s)
print("lantern: IPC HTTP/1 enabled")
PY4
# v6.8.4 root cause (akma's phone): radiance baseOpts sets
# AutoDetectInterface=true, so its internal sing-box creates a
# netlink network monitor, which Android bans for normal apps:
# config fetched + connect command OK, then "Failed to initialize
# tunnel: ... netlink socket in Android is banned" every attempt.
# Official Lantern avoids this with an Android platform interface;
# our novpn build has no TUN inside Lantern (KURD hev does TUN and
# excludes its own uid), so no interface monitor is needed at all.
# Disable it at every site that turns it on.
python3 - "$SRC" <<'PY5'
import sys, pathlib
root = pathlib.Path(sys.argv[1])
sites = {
    "vpn/boxoptions.go": ("\t\t\tAutoDetectInterface: true,",
        "\t\t\tAutoDetectInterface: false, // KURD_NO_NETLINK"),
    "vpn/vpn.go": ("\t\t\tAutoDetectInterface: true,",
        "\t\t\tAutoDetectInterface: false, // KURD_NO_NETLINK"),
    "peer/peer.go": ("opts.Route.AutoDetectInterface = true",
        "opts.Route.AutoDetectInterface = false // KURD_NO_NETLINK"),
    "peer/bridgebox.go": ("opts.Route.AutoDetectInterface = true",
        "opts.Route.AutoDetectInterface = false // KURD_NO_NETLINK"),
}
for rel, (old, new) in sites.items():
    p = root / rel; s = p.read_text()
    if "KURD_NO_NETLINK" in s:
        print("lantern: already patched", rel); continue
    assert old in s, f"AutoDetect anchor missing in {rel}"
    p.write_text(s.replace(old, new, 1))
    print("lantern: AutoDetectInterface off in", rel)
PY5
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
    -ldflags="-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384 -X github.com/getlantern/radiance/common.Version=9.1.1 -X github.com/getlantern/radiance/common.Commit=12674b8" \
    -o "$OUT/$3/liblanternd.so" ./cmd/lanternd
  ls -lh "$OUT/$3/liblanternd.so"
}
build arm64 aarch64-linux-android23 arm64-v8a
GOARM=7 build arm armv7a-linux-androideabi23 armeabi-v7a
