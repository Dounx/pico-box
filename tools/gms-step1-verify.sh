#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Step 1 (dry-run) verification for injecting GMS on PICO Space Pro (swan)
# under KernelSU late-load.
#
# What this script does (safe, reversible, NO system_server restart):
#   1. Verifies KernelSU root (u:r:ksu:s0) and PID 1 mount-namespace access.
#   2. Audits SELinux labels, mount count, dev.mnt.* props, overlayfs support,
#      and PICO ProcessIntercept / PowerGmsPolicy runtime state.
#   3. Tests SELinux chcon (u:object_r:system_file:s0) on /data/local/gms-test.
#   4. Stage A (preferred): Tests read-only multi-lowerdir overlayfs on
#      /system/priv-app and /system/etc/permissions, verifies visibility &
#      readability from unprivileged u:r:shell:s0, checks SELinux AVC logs,
#      and cleanly unmounts.
#   5. Stage B (fallback): Tests bind-mount mirroring on /product/etc/permissions
#      (only 9 small XML files), verifies visibility & readability from
#      u:r:shell:s0, checks AVC logs, and cleanly unmounts.
#   6. Cleans up all test mounts and /data/local/gms-test on exit.
#
# Usage:
#   ./tools/gms-step1-verify.sh               # run full Step 1 verification
#   SERIAL=<SERIAL> ./tools/gms-step1-verify.sh
#   ./tools/gms-step1-verify.sh --cleanup     # force cleanup of any leftover test state
set -euo pipefail

ADB_BIN="${ADB:-adb}"
SERIAL="${SERIAL:-}"
if [ -n "$SERIAL" ]; then
    ADB=("$ADB_BIN" -s "$SERIAL")
else
    ADB=("$ADB_BIN")
fi

TEST_ROOT="/data/local/gms-test"
DRY_APP_DIR="PicoGmsDryRun"
DRY_XML_FILE="pico-gms-dryrun.xml"

step() { printf '\n\033[36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '\033[32m[OK] %s\033[0m\n' "$*"; }
warn() { printf '\033[33m[WARN] %s\033[0m\n' "$*"; }
fail() { printf '\033[31m[FAIL] %s\033[0m\n' "$*"; }
die()  { printf '\033[31m[ERROR] %s\033[0m\n' "$*" >&2; exit 1; }

adbs() {
    "${ADB[@]}" shell -T "$@" | tr -d '\r'
}

SU_MODE=""
ksu_exec() {
    local cmd="$1"
    case "$SU_MODE" in
        su_m)
            printf '%s\n' "$cmd" | "${ADB[@]}" shell -T "su -M -c sh" | tr -d '\r'
            ;;
        su_nsenter)
            printf '%s\n' "$cmd" | "${ADB[@]}" shell -T "su -c 'nsenter -t 1 -m -- sh'" | tr -d '\r'
            ;;
        su_plain)
            printf '%s\n' "$cmd" | "${ADB[@]}" shell -T "su -c sh" | tr -d '\r'
            ;;
        *)
            die "Internal error: SU_MODE not initialized"
            ;;
    esac
}

cleanup_device() {
    [ -n "$SU_MODE" ] || return 0
    ksu_exec '
        for m in /system/etc/permissions /system/priv-app /product/etc/permissions; do
            if grep -q " $m " /proc/1/mountinfo 2>/dev/null; then
                # Only unmount if our test overlay/bind is on top
                if [ -e "$m/'"$DRY_APP_DIR"'" ] || [ -e "$m/'"$DRY_XML_FILE"'" ]; then
                    umount "$m" 2>/dev/null || umount -l "$m" 2>/dev/null || true
                fi
            fi
        done
        rm -rf "'"$TEST_ROOT"'"
    ' >/dev/null 2>&1 || true
}

check_adb() {
    step "1. Checking ADB connection"
    local count
    count=$("${ADB[@]}" devices 2>/dev/null | awk 'NR>1 && $2=="device" {c++} END {print c+0}')
    if [ "$count" -eq 0 ]; then
        die "No ADB device connected. Connect the headset via USB (or wireless ADB) and retry."
    fi
    if [ -z "$SERIAL" ] && [ "$count" -gt 1 ]; then
        die "Multiple ADB devices detected ($count). Set SERIAL=<serial> and retry."
    fi
    local model release fp
    model=$(adbs "getprop ro.product.device")
    release=$(adbs "uname -r")
    fp=$(adbs "getprop ro.build.fingerprint")
    ok "Connected: device=$model kernel=$release"
    printf '     fingerprint=%s\n' "$fp"
}

check_ksu() {
    step "2. Checking KernelSU root & PID 1 mount namespace"
    local id_out
    if ! id_out=$(adbs "su -c id" 2>/dev/null) || ! printf '%s' "$id_out" | grep -q 'uid=0'; then
        fail "KernelSU 'su' is not active on this boot."
        printf '     Please load KernelSU first:\n'
        printf '       ./host/setup.sh && ./host/picobox.sh ksu\n'
        exit 1
    fi
    printf '     su id: %s\n' "$id_out"
    if ! printf '%s' "$id_out" | grep -q 'u:r:ksu:s0'; then
        warn "Expected context u:r:ksu:s0, got: $id_out (temporary pbd root cannot mount system dirs)"
    else
        ok "KernelSU context verified (u:r:ksu:s0)"
    fi

    # Detect how to enter PID 1 mount namespace
    local ns1 ns_test
    SU_MODE="su_plain"
    ns1=$(ksu_exec "readlink /proc/1/ns/mnt")

    if ns_test=$(adbs "su -M -c 'readlink /proc/self/ns/mnt'" 2>/dev/null) && [ "$ns_test" = "$ns1" ]; then
        SU_MODE="su_m"
        ok "PID 1 mount namespace entry: su -M ($ns1)"
    elif ns_test=$(adbs "su -c 'nsenter -t 1 -m -- readlink /proc/self/ns/mnt'" 2>/dev/null) && [ "$ns_test" = "$ns1" ]; then
        SU_MODE="su_nsenter"
        ok "PID 1 mount namespace entry: su + nsenter -t 1 -m ($ns1)"
    else
        fail "Could not enter PID 1 mount namespace (init=$ns1, su -M / nsenter failed)."
        exit 1
    fi
}

if [ "${1:-}" = "--cleanup" ]; then
    check_adb
    check_ksu
    step "Cleaning up leftover test mounts and $TEST_ROOT"
    cleanup_device
    ok "Cleanup complete"
    exit 0
fi

trap cleanup_device EXIT

check_adb
check_ksu

step "3. Auditing baseline mounts, SELinux labels, and PICO GMS controls"
BASE_MOUNTS=$(ksu_exec "wc -l < /proc/1/mountinfo" | tr -d ' ')
BASE_DEV_MNT=$(adbs "getprop | grep -c '^\[dev\.mnt\.' || true" | tr -d ' ')
ENFORCE=$(adbs "getenforce")
PRIVAPP_ENFORCE=$(adbs "getprop ro.control_privapp_permissions")
HAS_OVERLAY=$(adbs "grep -w overlay /proc/filesystems || true")
PI_ENABLE=$(adbs "getprop persist.sys.process_intercept.enable")
PI_SWITCH=$(adbs "getprop persist.sys.processIntercept.enable")
TZ=$(adbs "getprop persist.sys.timezone")

printf '     SELinux=%s  ro.control_privapp_permissions=%s\n' "$ENFORCE" "$PRIVAPP_ENFORCE"
printf '     PID1 mountinfo lines=%s  dev.mnt.* props=%s\n' "$BASE_MOUNTS" "$BASE_DEV_MNT"
printf '     overlayfs in /proc/filesystems: %s\n' "${HAS_OVERLAY:-NONE}"
printf '     ProcessIntercept: enable=%s switch=%s timezone=%s\n' "${PI_ENABLE:-<default:1>}" "${PI_SWITCH:-<default:15>}" "${TZ:-<unset>}"

SYS_PRIV_CTX=$(ksu_exec "ls -Zd /system/priv-app | awk '{print \$1}'")
SYS_PERM_CTX=$(ksu_exec "ls -Zd /system/etc/permissions | awk '{print \$1}'")
SYS_CFG_CTX=$(ksu_exec "ls -Zd /system/etc/sysconfig | awk '{print \$1}'")
PROD_PRIV_CTX=$(ksu_exec "ls -Zd /product/priv-app | awk '{print \$1}'")
PROD_PERM_CTX=$(ksu_exec "ls -Zd /product/etc/permissions | awk '{print \$1}'")

printf '     Labels:\n'
printf '       /system/priv-app        = %s\n' "$SYS_PRIV_CTX"
printf '       /system/etc/permissions = %s\n' "$SYS_PERM_CTX"
printf '       /system/etc/sysconfig   = %s\n' "$SYS_CFG_CTX"
printf '       /product/priv-app       = %s\n' "$PROD_PRIV_CTX"
printf '       /product/etc/permissions= %s\n' "$PROD_PERM_CTX"

step "4. Testing staging directory & SELinux chcon on /data"
ksu_exec '
    set -e
    rm -rf "'"$TEST_ROOT"'"
    mkdir -p "'"$TEST_ROOT"'/overlay/priv-app/'"$DRY_APP_DIR"'"
    mkdir -p "'"$TEST_ROOT"'/overlay/permissions"
    printf "picobox-gms-dryrun-ok\n" > "'"$TEST_ROOT"'/overlay/priv-app/'"$DRY_APP_DIR"'/dummy.txt"
    printf "<permissions/>\n" > "'"$TEST_ROOT"'/overlay/permissions/'"$DRY_XML_FILE"'"
    chown -R 0:0 "'"$TEST_ROOT"'"
    chmod 755 "'"$TEST_ROOT"'" "'"$TEST_ROOT"'/overlay" "'"$TEST_ROOT"'/overlay/priv-app" "'"$TEST_ROOT"'/overlay/priv-app/'"$DRY_APP_DIR"'" "'"$TEST_ROOT"'/overlay/permissions"
    chmod 644 "'"$TEST_ROOT"'/overlay/priv-app/'"$DRY_APP_DIR"'/dummy.txt" "'"$TEST_ROOT"'/overlay/permissions/'"$DRY_XML_FILE"'"
    chcon -R "'"$SYS_PRIV_CTX"'" "'"$TEST_ROOT"'/overlay/priv-app"
    chcon -R "'"$SYS_PERM_CTX"'" "'"$TEST_ROOT"'/overlay/permissions"
'
STAGED_CTX=$(ksu_exec "ls -Z '$TEST_ROOT/overlay/priv-app/$DRY_APP_DIR/dummy.txt' | awk '{print \$1}'")
if [ "$STAGED_CTX" = "$SYS_PRIV_CTX" ]; then
    ok "chcon persisted on /data: $STAGED_CTX"
else
    fail "chcon mismatch: expected $SYS_PRIV_CTX, got $STAGED_CTX"
    exit 1
fi

OVERLAY_OK=0
step "5. Stage A: Testing read-only overlayfs on /system/priv-app & /system/etc/permissions"
if [ -z "$HAS_OVERLAY" ]; then
    warn "overlayfs not listed in /proc/filesystems; skipping Stage A"
else
    # Clear dmesg marker via timestamp
    AVC_BEFORE=$(ksu_exec "dmesg 2>/dev/null | grep -c 'avc:.*denied' || true" | tr -d ' ')
    if ksu_exec '
        set -e
        mount -t overlay overlay -o ro,lowerdir="'"$TEST_ROOT"'/overlay/priv-app:/system/priv-app" /system/priv-app
        mount -t overlay overlay -o ro,lowerdir="'"$TEST_ROOT"'/overlay/permissions:/system/etc/permissions" /system/etc/permissions
    '; then
        AFTER_MOUNTS=$(ksu_exec "wc -l < /proc/1/mountinfo" | tr -d ' ')
        AFTER_DEV_MNT=$(adbs "getprop | grep -c '^\[dev\.mnt\.' || true" | tr -d ' ')
        SHELL_READ_APP=$(adbs "cat /system/priv-app/$DRY_APP_DIR/dummy.txt 2>&1 || true")
        SHELL_READ_XML=$(adbs "cat /system/etc/permissions/$DRY_XML_FILE 2>&1 || true")
        ORIG_CHECK=$(adbs "ls -d /system/priv-app/settings /system/etc/permissions/privapp-permissions-platform.xml 2>/dev/null | wc -l" | tr -d ' ')
        LIVE_CTX=$(adbs "ls -Z /system/priv-app/$DRY_APP_DIR/dummy.txt 2>&1 | awk '{print \$1}'")
        AVC_AFTER=$(ksu_exec "dmesg 2>/dev/null | grep -c 'avc:.*denied' || true" | tr -d ' ')
        AVC_NEW=$((AVC_AFTER - AVC_BEFORE))

        printf '     mountinfo delta: +%d  dev.mnt.* delta: +%d\n' "$((AFTER_MOUNTS - BASE_MOUNTS))" "$((AFTER_DEV_MNT - BASE_DEV_MNT))"
        printf '     u:r:shell:s0 read dummy.txt: %s\n' "$SHELL_READ_APP"
        printf '     u:r:shell:s0 read dryrun.xml: %s\n' "$SHELL_READ_XML"
        printf '     u:r:shell:s0 visible context: %s\n' "$LIVE_CTX"
        printf '     original entries still intact: %s/2\n' "$ORIG_CHECK"
        printf '     new dmesg AVC denials during test: %d\n' "$AVC_NEW"
        if [ "$AVC_NEW" -gt 0 ]; then
            warn "Recent AVC lines:"
            ksu_exec "dmesg 2>/dev/null | grep 'avc:.*denied' | tail -n 10" || true
        fi

        if [ "$SHELL_READ_APP" = "picobox-gms-dryrun-ok" ] && [ "$SHELL_READ_XML" = "<permissions/>" ] && [ "$ORIG_CHECK" = "2" ]; then
            OVERLAY_OK=1
            ok "Stage A (overlayfs on /system) PASSED!"
        else
            warn "Stage A mounted, but unprivileged shell verification failed (likely SELinux on overlayfs)."
        fi

        # Unmount Stage A cleanly before Stage B
        ksu_exec "umount /system/etc/permissions && umount /system/priv-app" || {
            warn "Normal umount failed, retrying lazy unmount"
            ksu_exec "umount -l /system/etc/permissions; umount -l /system/priv-app" || true
        }
        if adbs "[ ! -e /system/priv-app/$DRY_APP_DIR ] && echo gone" | grep -q gone; then
            ok "Stage A unmounted cleanly"
        else
            warn "Stage A dry-run path still visible after umount"
        fi
    else
        warn "Stage A mount -t overlay failed"
    fi
fi

BIND_OK=0
step "6. Stage B: Testing bind-mount fallback on /product/etc/permissions"
AVC_BEFORE=$(ksu_exec "dmesg 2>/dev/null | grep -c 'avc:.*denied' || true" | tr -d ' ')
if ksu_exec '
    set -e
    mkdir -p "'"$TEST_ROOT"'/bind/permissions"
    cp -a /product/etc/permissions/. "'"$TEST_ROOT"'/bind/permissions/"
    printf "<permissions/>\n" > "'"$TEST_ROOT"'/bind/permissions/'"$DRY_XML_FILE"'"
    chown -R 0:0 "'"$TEST_ROOT"'/bind/permissions"
    chmod 755 "'"$TEST_ROOT"'/bind/permissions"
    chmod 644 "'"$TEST_ROOT"'/bind/permissions/"*
    chcon -R "'"$PROD_PERM_CTX"'" "'"$TEST_ROOT"'/bind/permissions"
    mount --bind "'"$TEST_ROOT"'/bind/permissions" /product/etc/permissions
    mount -o remount,ro,bind /product/etc/permissions 2>/dev/null || true
'; then
    AFTER_MOUNTS=$(ksu_exec "wc -l < /proc/1/mountinfo" | tr -d ' ')
    SHELL_READ_XML=$(adbs "cat /product/etc/permissions/$DRY_XML_FILE 2>&1 || true")
    ORIG_COUNT=$(adbs "ls /product/etc/permissions/*.xml 2>/dev/null | wc -l" | tr -d ' ')
    LIVE_CTX=$(adbs "ls -Z /product/etc/permissions/$DRY_XML_FILE 2>&1 | awk '{print \$1}'")
    AVC_AFTER=$(ksu_exec "dmesg 2>/dev/null | grep -c 'avc:.*denied' || true" | tr -d ' ')
    AVC_NEW=$((AVC_AFTER - AVC_BEFORE))

    printf '     mountinfo delta: +%d\n' "$((AFTER_MOUNTS - BASE_MOUNTS))"
    printf '     u:r:shell:s0 read dryrun.xml: %s\n' "$SHELL_READ_XML"
    printf '     u:r:shell:s0 visible context: %s\n' "$LIVE_CTX"
    printf '     XML files visible in /product/etc/permissions: %s\n' "$ORIG_COUNT"
    printf '     new dmesg AVC denials during test: %d\n' "$AVC_NEW"
    if [ "$AVC_NEW" -gt 0 ]; then
        warn "Recent AVC lines:"
        ksu_exec "dmesg 2>/dev/null | grep 'avc:.*denied' | tail -n 10" || true
    fi

    if [ "$SHELL_READ_XML" = "<permissions/>" ] && [ "${ORIG_COUNT:-0}" -ge 5 ]; then
        BIND_OK=1
        ok "Stage B (bind-mount on /product) PASSED!"
    else
        warn "Stage B mounted, but unprivileged shell verification failed."
    fi

    ksu_exec "umount /product/etc/permissions" || ksu_exec "umount -l /product/etc/permissions" || true
    if adbs "[ ! -e /product/etc/permissions/$DRY_XML_FILE ] && echo gone" | grep -q gone; then
        ok "Stage B unmounted cleanly"
    else
        warn "Stage B dry-run path still visible after umount"
    fi
else
    warn "Stage B bind-mount failed"
fi

step "7. Cleanup & Summary"
cleanup_device
FINAL_MOUNTS=$(ksu_exec "wc -l < /proc/1/mountinfo" | tr -d ' ')
printf '     Baseline mounts=%s  Final mounts=%s\n' "$BASE_MOUNTS" "$FINAL_MOUNTS"

echo ""
if [ "$OVERLAY_OK" = "1" ]; then
    ok "RECOMMENDED STRATEGY FOR STEP 2: read-only overlayfs on /system/{priv-app,etc/permissions,etc/sysconfig}"
    echo "     (Zero APK copying, <=3 mount points, ALLOW_ALL SystemConfig flags)"
elif [ "$BIND_OK" = "1" ]; then
    ok "RECOMMENDED STRATEGY FOR STEP 2: bind-mount mirror on /product/{priv-app,etc/permissions,etc/sysconfig}"
    echo "     (Only 8 existing priv-app dirs on /product; avoids overlayfs SELinux restrictions)"
else
    fail "Both Stage A (overlayfs) and Stage B (bind-mount) failed; inspect AVC denials above."
    exit 1
fi
