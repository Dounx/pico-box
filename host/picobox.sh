#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Host-side command helper for PicoBox (optional — the app works on its own
# once Shizuku is bootstrapped, but this makes automation/testing easy).
#
#   ./host/picobox.sh status
#   ./host/picobox.sh deploy
#   ./host/picobox.sh root            # one-tap temporary root
#   ./host/picobox.sh exec 'id'
#   ./host/picobox.sh ksu             # install manager if needed + load LKM
#   ./host/picobox.sh mode auto|uar|exp   # select root method (persisted)
#   ./host/picobox.sh gms             # install/enable Google Play Services (needs KSU)
#   ./host/picobox.sh stop
#   ./host/picobox.sh clear           # remove PARKED marker (after a failed run)
#   ./host/picobox.sh reboot
#   ./host/picobox.sh log             # dump the app log
set -euo pipefail

PKG="com.dounx.picobox"
ADB_BIN="${ADB:-adb}"
SERIAL="${SERIAL:-}"
if [ -n "$SERIAL" ]; then
    ADB=("$ADB_BIN" -s "$SERIAL")
else
    ADB=("$ADB_BIN")
fi
adbs() { "${ADB[@]}" shell "$@"; }

wake() { "${ADB[@]}" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true; }
prep() {
    wake
    if [ "${FORCE_COLD:-1}" = "1" ]; then
        "${ADB[@]}" shell am force-stop "$PKG" >/dev/null 2>&1 || true
        sleep 1
    fi
}
START=("${ADB[@]}" shell am start -n "$PKG/.MainActivity")

prep
case "${1:-}" in
    status)   "${START[@]}" --es cmd status ;;
    deploy)   "${START[@]}" --es cmd deploy ;;
    root)     "${START[@]}" --es cmd root ;;
    ksu)      "${START[@]}" --es cmd ksu ;;
    mode)
        case "${2:-}" in
            auto|uar|exp) "${START[@]}" --es cmd mode --es arg "$2" ;;
            *) echo "usage: $0 mode auto|uar|exp" >&2; exit 2 ;;
        esac ;;
    gms)      "${START[@]}" --es cmd gms ;;
    installksu) "${START[@]}" --es cmd installksu ;;
    stop)     "${START[@]}" --es cmd stop ;;
    clear)    "${START[@]}" --es cmd clear ;;
    reboot)   "${START[@]}" --es cmd reboot ;;
    exec)
        shift
        [ $# -ge 1 ] || { echo "usage: $0 exec '<command>'" >&2; exit 2; }
        # Single device-side shell word: quote for the *device* sh.
        escaped=$(printf '%s' "$*" | sed "s/'/'\\\\''/g")
        "${ADB[@]}" shell "am start -n $PKG/.MainActivity --es cmd exec --es arg '$escaped'" ;;
    log)
        "${ADB[@]}" logcat -d 2>/dev/null | grep -E "PicoBox|PicoBoxShizuku|PicoBoxShell|PicoBoxRoot|PicoBoxDeploy" | tail -80 ;;
    shell)
        adbs "${@:2}" ;;
    logcat)
        "${ADB[@]}" logcat -d -s PicoBox PicoBoxShizuku PicoBoxShell PicoBoxDeploy PicoBoxRoot 2>&1 | tail -100 ;;
    *)
        sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
        exit 2 ;;
esac
