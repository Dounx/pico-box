#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Bootstrap PicoBox on a PICO Space Pro over ADB.
#
#   ./host/setup.sh                    # auto-detect the only connected device
#   SERIAL=<SERIAL> ./host/setup.sh
#
# What it does (idempotent, run once per device boot):
#   1. install/refresh dist/PicoBox.apk
#   2. install Shizuku if missing
#   3. start the Shizuku server through its native starter
#      (Shizuku v13.6 has no start.sh; the starter is lib/arm64/libshizuku.so)
#   4. grant PicoBox the Shizuku API permission non-interactively and
#      restart the server so it reloads its client config
#   5. wake the headset and launch PicoBox
#
# Shizuku's server does not survive a reboot, so steps 3, 4 (only when the
# grant is missing) and 5 must be repeated after every reboot.
set -euo pipefail

cd "$(dirname "$0")/.."
ROOT=$(pwd)

PKG="com.dounx.picobox"
SHIZUKU_PKG="moe.shizuku.privileged.api"
APK="${APK:-$ROOT/dist/PicoBox.apk}"
SHIZUKU_APK="${SHIZUKU_APK:-$ROOT/payload/shizuku.apk}"
ADB_BIN="${ADB:-adb}"
SERIAL="${SERIAL:-}"

if [ -n "$SERIAL" ]; then
    ADB=("$ADB_BIN" -s "$SERIAL")
else
    ADB=("$ADB_BIN")
fi

step() { printf '\n\033[36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '\033[32m%s\033[0m\n' "$*"; }
warn() { printf '\033[33m%s\033[0m\n' "$*"; }
die()  { printf '\033[31m%s\033[0m\n' "$*" >&2; exit 1; }

adbs() { "${ADB[@]}" shell "$@"; }

wait_device() {
    step "Waiting for device"
    for _ in $(seq 1 60); do
        b=$(adbs getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
        if [ "$b" = "1" ]; then
            ok "device is up: $(adbs getprop ro.product.model | tr -d '\r') / $(adbs getprop ro.product.device | tr -d '\r')"
            return 0
        fi
        sleep 3
    done
    die "device not reachable over adb (check USB debugging)"
}

install_apks() {
    step "Installing PicoBox"
    [ -f "$APK" ] || die "missing $APK — run ./build.sh first"
    local out
    if ! out=$("${ADB[@]}" install -r -d "$APK" 2>&1); then
        if printf '%s' "$out" | grep -q 'INSTALL_FAILED_UPDATE_INCOMPATIBLE'; then
            warn "已安装的 PicoBox 与本 APK 签名不同，卸载旧版后重装（仅清除应用偏好）"
            "${ADB[@]}" uninstall "$PKG" >/dev/null 2>&1 || true
            if ! out=$("${ADB[@]}" install "$APK" 2>&1); then
                printf '%s\n' "$out" >&2
                die "PicoBox install failed"
            fi
        else
            printf '%s\n' "$out" >&2
            die "PicoBox install failed"
        fi
    fi
    ok "PicoBox installed"

    if adbs pm path "$SHIZUKU_PKG" 2>/dev/null | grep -q '^package:'; then
        ok "Shizuku already installed"
    else
        step "Installing Shizuku"
        [ -f "$SHIZUKU_APK" ] || die "missing $SHIZUKU_APK"
        "${ADB[@]}" install -r "$SHIZUKU_APK" >/dev/null
        ok "Shizuku installed"
    fi
}

shizuku_lib() {
    local abi apk base
    abi=$(adbs getprop ro.product.cpu.abi | tr -d '\r')
    case "$abi" in
        arm64-v8a) abi="arm64" ;;
        armeabi-v7a) abi="arm" ;;
        x86_64) abi="x86_64" ;;
    esac
    apk=$(adbs pm path "$SHIZUKU_PKG" | tr -d '\r' | sed 's/^package://')
    [ -n "$apk" ] || return 1
    base=$(dirname "$apk")
    echo "$base/lib/$abi/libshizuku.so"
}

start_shizuku() {
    step "Starting Shizuku server"
    local lib pid
    lib=$(shizuku_lib) || die "cannot locate Shizuku native starter"
    pid=$(adbs pidof shizuku_server 2>/dev/null | tr -d '\r' || true)
    if [ -n "$pid" ]; then
        ok "shizuku_server already running (pid=$pid)"
        return 0
    fi
    adbs "$lib" 2>&1 | sed 's/^/    /' || true
    sleep 2
    pid=$(adbs pidof shizuku_server 2>/dev/null | tr -d '\r' || true)
    [ -n "$pid" ] || die "shizuku_server did not start"
    ok "shizuku_server running (pid=$pid)"
}

grant_shizuku_permission() {
    step "Granting PicoBox the Shizuku API permission"
    local uid json_json
    uid=$(adbs cmd package list packages -U | tr -d '\r' | grep "package:$PKG " | sed 's/.*uid://')
    [ -n "$uid" ] || die "cannot determine $PKG uid"

    json_json=$(adbs cat /data/user_de/0/com.android.shell/shizuku.json 2>/dev/null | tr -d '\r' || true)
    if [ -z "$json_json" ]; then
        json_json='{"version":2,"packages":[]}'
    fi

    local merged py=""
    if [ -n "${PYTHON:-}" ]; then
        py="$PYTHON"
    else
        for c in python python3; do
            if command -v "$c" >/dev/null 2>&1 && "$c" -c 'import json' >/dev/null 2>&1; then
                py="$c"
                break
            fi
        done
    fi
    [ -n "$py" ] || die "python3/python not found (needed to update Shizuku's permission file)"
    merged=$("$py" - "$json_json" "$uid" "$PKG" <<'PY'
import json, sys
old, uid, pkg = sys.argv[1], int(sys.argv[2]), sys.argv[3]
data = json.loads(old)
pkgs = [p for p in data.get("packages", []) if pkg not in p.get("packages", [])]
pkgs.append({"uid": uid, "flags": 2, "packages": [pkg]})
data["version"] = 2
data["packages"] = pkgs
print(json.dumps(data, separators=(",", ":")))
PY
)

    if [ "$merged" = "$json_json" ]; then
        ok "permission entry already present"
        return 0
    fi
    printf '%s' "$merged" | adbs 'cat > /data/user_de/0/com.android.shell/shizuku.json'
    ok "permission entry written"

    step "Restarting Shizuku so it reloads the client config"
    local pid lib
    pid=$(adbs pidof shizuku_server | tr -d '\r')
    [ -n "$pid" ] && adbs "kill $pid" || true
    sleep 2
    lib=$(shizuku_lib)
    adbs "$lib" >/dev/null 2>&1 || true
    sleep 2
    pid=$(adbs pidof shizuku_server 2>/dev/null | tr -d '\r' || true)
    [ -n "$pid" ] || die "shizuku_server did not restart"
    ok "shizuku_server restarted (pid=$pid)"
}

launch_app() {
    step "Launching PicoBox"
    adbs input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
    adbs am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || die "cannot launch PicoBox"
    ok "PicoBox launched — open it from the headset launcher if it is not in front"
}

wait_device
install_apks
start_shizuku
grant_shizuku_permission
launch_app

printf '\n'
ok "Done."
echo "  - 头显里打开 PicoBox，点「一键临时 Root」或「加载 KernelSU」。"
echo "  - 每次重启后重跑一次本脚本（Shizuku 服务不会自启动）。"
echo "  - 命令行方式: ./host/picobox.sh root|ksu|status|exec 'id'"
