#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Install / enable / inspect / disable Google Mobile Services (GMS) on
# PICO Space Pro (swan, Android 16, PICO OS 6.4.0) via KernelSU + /product
# bind-mount + ksud soft-reboot.
#
# Non-persistent & safe: never writes to /system, /product, /vendor, or /boot.
# A normal reboot always restores the headset to a clean stock state.
#
# Usage:
#   ./tools/gms-install.sh stage [--zip <MindTheGapps.zip>]
#   ./tools/gms-install.sh enable [--keep-intercept]
#   ./tools/gms-install.sh status
#   ./tools/gms-install.sh disable
#   ./tools/gms-install.sh clean
set -euo pipefail

cd "$(dirname "$0")/.."
ROOT=$(pwd)

ADB_BIN="${ADB:-adb}"
SERIAL="${SERIAL:-}"
if [ -n "$SERIAL" ]; then
    ADB=("$ADB_BIN" -s "$SERIAL")
else
    ADB=("$ADB_BIN")
fi

DEV_GMS_ROOT="/data/local/gms"
DEV_PROD_MIRROR="$DEV_GMS_ROOT/product"
DEV_GMS_OVERLAY="$DEV_GMS_ROOT/overlay"
LOCAL_STAGE_DIR="$ROOT/build/gms/staged"

step() { printf '\n\033[36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '\033[32m[OK] %s\033[0m\n' "$*"; }
warn() { printf '\033[33m[WARN] %s\033[0m\n' "$*"; }
fail() { printf '\033[31m[FAIL] %s\033[0m\n' "$*"; }
die()  { printf '\033[31m[ERROR] %s\033[0m\n' "$*" >&2; exit 1; }

adbs() {
    "${ADB[@]}" shell -T "$@" | tr -d '\r'
}

ksu_m() {
    local cmd="$1"
    printf '%s\n' "$cmd" | "${ADB[@]}" shell -T "su -M -c sh" | tr -d '\r'
}

check_device_and_ksu() {
    local count
    count=$("${ADB[@]}" devices 2>/dev/null | awk 'NR>1 && $2=="device" {c++} END {print c+0}')
    [ "$count" -gt 0 ] || die "No ADB device connected."
    if [ -z "$SERIAL" ] && [ "$count" -gt 1 ]; then
        die "Multiple ADB devices detected ($count). Set SERIAL=<serial>."
    fi
    local id_out
    id_out=$(adbs "su -M -c id" 2>/dev/null || true)
    if ! printf '%s' "$id_out" | grep -q 'uid=0'; then
        die "KernelSU (su -M) is not active. Run: ./host/setup.sh && ./host/picobox.sh ksu"
    fi
}

find_gapps_zip() {
    local explicit="${1:-}"
    if [ -n "$explicit" ]; then
        [ -f "$explicit" ] || die "GApps zip not found: $explicit"
        printf '%s' "$explicit"
        return
    fi
    local found
    found=$(ls -t "$ROOT"/build/gms/MindTheGapps-16*.zip 2>/dev/null | head -n 1 || true)
    [ -n "$found" ] || die "No MindTheGapps-16*.zip found in build/gms/. Pass --zip <path>."
    printf '%s' "$found"
}

write_swan_privapp_xml() {
    local out="$1"
    cat >"$out" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<!--
  PICO Space Pro (swan, Android 16) supplemental privapp-permissions allowlist.
  1) Moves com.google.android.gsf allowlist to /product to match /product/priv-app/GoogleServicesFramework.
  2) Adds ACCESS_DOWNLOAD_MANAGER(_ADVANCED), which PICO OS 6 declares as privileged.
-->
<permissions>
    <privapp-permissions package="com.google.android.gsf">
        <permission name="android.permission.ACCESS_CACHE_FILESYSTEM"/>
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER"/>
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED"/>
        <permission name="android.permission.BACKUP"/>
        <permission name="android.permission.CHANGE_COMPONENT_ENABLED_STATE"/>
        <permission name="android.permission.DUMP"/>
        <permission name="android.permission.INTERACT_ACROSS_USERS"/>
        <permission name="android.permission.INVOKE_CARRIER_SETUP"/>
        <permission name="android.permission.MANAGE_USERS"/>
        <permission name="android.permission.MASTER_CLEAR"/>
        <permission name="android.permission.READ_DREAM_STATE"/>
        <permission name="android.permission.READ_NETWORK_USAGE_HISTORY"/>
        <permission name="android.permission.REBOOT"/>
        <permission name="android.permission.RECEIVE_DATA_ACTIVITY_CHANGE"/>
        <permission name="android.permission.RECOVERY"/>
        <permission name="android.permission.SET_TIME"/>
        <permission name="android.permission.STATUS_BAR"/>
        <permission name="android.permission.UPDATE_DEVICE_STATS"/>
        <permission name="android.permission.WRITE_GSERVICES"/>
        <permission name="android.permission.WRITE_SECURE_SETTINGS"/>
    </privapp-permissions>

    <privapp-permissions package="com.google.android.gms">
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER"/>
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED"/>
    </privapp-permissions>

    <privapp-permissions package="com.android.vending">
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER"/>
        <permission name="android.permission.ACCESS_DOWNLOAD_MANAGER_ADVANCED"/>
    </privapp-permissions>
</permissions>
EOF
}

cmd_stage() {
    local zip_arg=""
    while [ $# -gt 0 ]; do
        case "$1" in
            --zip) zip_arg="${2:-}"; shift 2 ;;
            *) die "Unknown option for stage: $1" ;;
        esac
    done

    check_device_and_ksu
    local gapps_zip
    gapps_zip=$(find_gapps_zip "$zip_arg")
    step "1. Staging core GMS payload from $(basename "$gapps_zip")"

    rm -rf "$LOCAL_STAGE_DIR"
    mkdir -p "$LOCAL_STAGE_DIR/priv-app/GmsCore" \
             "$LOCAL_STAGE_DIR/priv-app/Phonesky" \
             "$LOCAL_STAGE_DIR/priv-app/GoogleServicesFramework" \
             "$LOCAL_STAGE_DIR/priv-app/GooglePartnerSetup" \
             "$LOCAL_STAGE_DIR/etc/permissions" \
             "$LOCAL_STAGE_DIR/etc/sysconfig"

    unzip -p "$gapps_zip" system/product/priv-app/GmsCore/GmsCore.apk \
        > "$LOCAL_STAGE_DIR/priv-app/GmsCore/GmsCore.apk"
    unzip -p "$gapps_zip" system/product/priv-app/Phonesky/Phonesky.apk \
        > "$LOCAL_STAGE_DIR/priv-app/Phonesky/Phonesky.apk"
    unzip -p "$gapps_zip" system/system_ext/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk \
        > "$LOCAL_STAGE_DIR/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk"
    unzip -p "$gapps_zip" system/product/priv-app/GooglePartnerSetup/GooglePartnerSetup.apk \
        > "$LOCAL_STAGE_DIR/priv-app/GooglePartnerSetup/GooglePartnerSetup.apk"

    unzip -p "$gapps_zip" system/product/etc/permissions/privapp-permissions-google-product.xml \
        > "$LOCAL_STAGE_DIR/etc/permissions/privapp-permissions-google-product.xml"
    unzip -p "$gapps_zip" system/product/etc/permissions/privapp-permissions-mtg.xml \
        > "$LOCAL_STAGE_DIR/etc/permissions/privapp-permissions-mtg.xml"
    write_swan_privapp_xml "$LOCAL_STAGE_DIR/etc/permissions/privapp-permissions-google-swan.xml"

    unzip -p "$gapps_zip" system/product/etc/sysconfig/google.xml \
        > "$LOCAL_STAGE_DIR/etc/sysconfig/google.xml"
    unzip -p "$gapps_zip" system/product/etc/sysconfig/google-hiddenapi-package-allowlist.xml \
        > "$LOCAL_STAGE_DIR/etc/sysconfig/google-hiddenapi-package-allowlist.xml"
    unzip -p "$gapps_zip" system/product/etc/sysconfig/sysconfig-mtg.xml \
        > "$LOCAL_STAGE_DIR/etc/sysconfig/sysconfig-mtg.xml"

    ok "Staged locally ($(du -sh "$LOCAL_STAGE_DIR" | awk '{print $1}'))"

    step "2. Pushing GMS overlay to device ($DEV_GMS_OVERLAY)"
    # Push via /data/local/tmp first (adb push runs as shell) then move into /data/local/gms
    adbs "rm -rf /data/local/tmp/gms-stage && mkdir -p /data/local/tmp/gms-stage"
    "${ADB[@]}" push "$LOCAL_STAGE_DIR/." /data/local/tmp/gms-stage/

    step "3. Building /product mirror on device ($DEV_PROD_MIRROR)"
    local fp
    fp=$(adbs "getprop ro.build.fingerprint")
    ksu_m '
        set -e
        # Make sure we are NOT copying from an already-mounted overlay
        for m in /product/priv-app /product/etc/permissions /product/etc/sysconfig; do
            if [ -e "$m/GmsCore" ] || [ -e "$m/privapp-permissions-google-swan.xml" ] || [ -e "$m/sysconfig-mtg.xml" ]; then
                echo "ERROR: $m already appears to be GMS-mounted. Run disable or reboot before re-staging." >&2
                exit 1
            fi
        done

        mkdir -p "'"$DEV_GMS_ROOT"'"
        rm -rf "'"$DEV_GMS_OVERLAY"'"
        mv /data/local/tmp/gms-stage "'"$DEV_GMS_OVERLAY"'"

        CUR_FP=""
        [ -f "'"$DEV_GMS_ROOT"'/base_fingerprint" ] && CUR_FP=$(cat "'"$DEV_GMS_ROOT"'/base_fingerprint")

        if [ "$CUR_FP" != "'"$fp"'" ] || [ ! -d "'"$DEV_PROD_MIRROR"'/priv-app/XRRuntime" ]; then
            echo "[*] Copying stock /product/{priv-app,etc/permissions,etc/sysconfig} (~217 MB)..."
            rm -rf "'"$DEV_PROD_MIRROR"'"
            mkdir -p "'"$DEV_PROD_MIRROR"'/priv-app" "'"$DEV_PROD_MIRROR"'/etc/permissions" "'"$DEV_PROD_MIRROR"'/etc/sysconfig"
            cp -a /product/priv-app/. "'"$DEV_PROD_MIRROR"'/priv-app/"
            cp -a /product/etc/permissions/. "'"$DEV_PROD_MIRROR"'/etc/permissions/"
            cp -a /product/etc/sysconfig/. "'"$DEV_PROD_MIRROR"'/etc/sysconfig/"
            printf "%s\n" "'"$fp"'" > "'"$DEV_GMS_ROOT"'/base_fingerprint"
        else
            echo "[*] Reusing existing stock /product mirror for fingerprint '"$fp"'"
            rm -rf "'"$DEV_PROD_MIRROR"'/priv-app/GmsCore" \
                   "'"$DEV_PROD_MIRROR"'/priv-app/Phonesky" \
                   "'"$DEV_PROD_MIRROR"'/priv-app/GoogleServicesFramework" \
                   "'"$DEV_PROD_MIRROR"'/priv-app/GooglePartnerSetup"
        fi

        echo "[*] Merging staged GMS into mirror..."
        cp -a "'"$DEV_GMS_OVERLAY"'/priv-app/." "'"$DEV_PROD_MIRROR"'/priv-app/"
        cp -a "'"$DEV_GMS_OVERLAY"'/etc/permissions/." "'"$DEV_PROD_MIRROR"'/etc/permissions/"
        cp -a "'"$DEV_GMS_OVERLAY"'/etc/sysconfig/." "'"$DEV_PROD_MIRROR"'/etc/sysconfig/"

        echo "[*] Fixing ownership, permissions, and SELinux context (u:object_r:system_file:s0)..."
        chown -R 0:0 "'"$DEV_PROD_MIRROR"'"
        find "'"$DEV_PROD_MIRROR"'" -type d -exec chmod 755 {} +
        find "'"$DEV_PROD_MIRROR"'" -type f -exec chmod 644 {} +
        chcon -R u:object_r:system_file:s0 "'"$DEV_PROD_MIRROR"'"

        du -sh "'"$DEV_PROD_MIRROR"'"
        ls -1 "'"$DEV_PROD_MIRROR"'/priv-app"
    '
    ok "Device GMS mirror ready at $DEV_PROD_MIRROR"
}

cmd_enable() {
    local keep_intercept=0
    local no_reboot=0
    while [ $# -gt 0 ]; do
        case "$1" in
            --keep-intercept) keep_intercept=1; shift ;;
            --no-reboot) no_reboot=1; shift ;;
            *) die "Unknown option for enable: $1" ;;
        esac
    done

    check_device_and_ksu
    step "1. Mounting GMS mirror onto /product in PID 1 mount namespace"
    ksu_m '
        set -e
        [ -f "'"$DEV_PROD_MIRROR"'/priv-app/GmsCore/GmsCore.apk" ] || {
            echo "ERROR: Mirror not staged. Run: ./tools/gms-install.sh stage" >&2
            exit 1
        }
        # Ensure labels are intact
        chcon -R u:object_r:system_file:s0 "'"$DEV_PROD_MIRROR"'"

        mount_if_needed() {
            src="$1"
            dst="$2"
            marker="$3"
            if [ -e "$dst/$marker" ]; then
                echo "[=] Already mounted: $dst"
                return 0
            fi
            mount --bind "$src" "$dst"
            mount -o remount,ro,bind "$dst" 2>/dev/null || true
            echo "[+] Bind-mounted: $src -> $dst"
        }

        mount_if_needed "'"$DEV_PROD_MIRROR"'/priv-app"        /product/priv-app        GmsCore/GmsCore.apk
        mount_if_needed "'"$DEV_PROD_MIRROR"'/etc/permissions" /product/etc/permissions privapp-permissions-google-swan.xml
        mount_if_needed "'"$DEV_PROD_MIRROR"'/etc/sysconfig"   /product/etc/sysconfig   sysconfig-mtg.xml
    '

    if [ "$keep_intercept" = "0" ]; then
        step "2. Relaxing PICO ProcessIntercept (in-memory only, resets on reboot)"
        ksu_m '/data/adb/ksud resetprop persist.sys.process_intercept.enable 0' || warn "resetprop failed"
        ok "persist.sys.process_intercept.enable = $(adbs 'getprop persist.sys.process_intercept.enable')"
    fi

    if [ "$no_reboot" = "1" ]; then
        ok "Mounts applied (--no-reboot specified; run /data/adb/ksud soft-reboot to trigger PMS scan)"
        return 0
    fi

    step "3. Patching SELinux rules (hal_audio_default for soft-reboot + gmscore_app for PICO Spatial UI)"
    ksu_m '/data/adb/ksud sepolicy patch "allow hal_audio_default hal_audio_default socket *
allow hal_audio_default vendor_pd_locater_dbg_prop file *
allow gmscore_app spatial_container_service service_manager find
allow gmscore_app apprecordservice_service service_manager find
allow gmscore_app vendor_hal_unsignedhexlp_service service_manager find
allow gmscore_app pxr_notification_service service_manager find
allow gmscore_app pvr_manager_service service_manager find
allow gmscore_app pxrconfigurationservice_service service_manager find
allow gmscore_app pxrhmdservice_service service_manager find
allow gmscore_app pxr_net_service service_manager find" >/dev/null
cp /sys/fs/selinux/policy /data/local/tmp/cur_sepolicy
dd if=/data/local/tmp/cur_sepolicy of=/sys/fs/selinux/load bs=4194304 >/dev/null 2>&1 || true
rm -f /data/local/tmp/cur_sepolicy'
    ok "SELinux live rules applied and servicemanager AVC flushed"

    step "4. Triggering framework soft-reboot (ksud soft-reboot)"
    local old_ss_pid
    old_ss_pid=$(adbs "pidof system_server || true")
    printf '     old system_server pid=%s\n' "${old_ss_pid:-none}"
    adbs "logcat -c" >/dev/null 2>&1 || true
    ksu_m "/data/adb/ksud soft-reboot"

    printf '     Waiting for new system_server and boot completion (up to 60s)...\n'
    local i=0
    local new_ss_pid=""
    local boot_done=""
    while [ "$i" -lt 30 ]; do
        sleep 2
        i=$((i + 1))
        new_ss_pid=$(adbs "pidof system_server || true" 2>/dev/null || true)
        boot_done=$(adbs "getprop sys.boot_completed || true" 2>/dev/null || true)
        if [ -n "$new_ss_pid" ] && [ "$new_ss_pid" != "$old_ss_pid" ] && [ "$boot_done" = "1" ]; then
            # Also check package service is responding
            if adbs "pm path com.google.android.gms" 2>/dev/null | grep -q '^package:'; then
                ok "Soft-reboot complete! new system_server pid=$new_ss_pid (${i}x2s)"
                break
            fi
        fi
        printf '     [%2ds] system_server=%s boot_completed=%s\n' "$((i*2))" "${new_ss_pid:-starting}" "${boot_done:-0}"
    done

    if [ "$boot_done" != "1" ]; then
        fail "sys.boot_completed did not reach 1 within 60s!"
        warn "Checking logcat for PackageManager / privapp / SystemServer errors:"
        adbs "logcat -d | grep -iE 'Privileged permission|SystemServer|PackageManager.*Exception|FATAL EXCEPTION' | tail -n 30" || true
        exit 1
    fi

    step "5. Verifying scanned GMS packages & granting baseline runtime permissions"
    for pkg in com.google.android.gms com.android.vending com.google.android.gsf com.google.android.partnersetup; do
        local p
        p=$(adbs "pm path $pkg 2>/dev/null || true")
        if [ -n "$p" ]; then
            local flags
            flags=$(adbs "dumpsys package $pkg | grep -E 'pkgFlags=|privatePkgFlags=' | tr '\n' ' '")
            ok "$pkg -> $p"
            printf '     %s\n' "$flags"
        else
            fail "$pkg NOT found by PackageManager!"
        fi
    done

    # Best-effort baseline runtime grants for GMS (including BLE/FIDO passkey & Nearby)
    ksu_m '
        for perm in \
            android.permission.BLUETOOTH_SCAN \
            android.permission.BLUETOOTH_CONNECT \
            android.permission.BLUETOOTH_ADVERTISE \
            android.permission.NEARBY_WIFI_DEVICES \
            android.permission.CAMERA \
            android.permission.ACCESS_FINE_LOCATION \
            android.permission.ACCESS_COARSE_LOCATION \
            android.permission.ACCESS_BACKGROUND_LOCATION \
            android.permission.GET_ACCOUNTS \
            android.permission.READ_CONTACTS \
            android.permission.WRITE_CONTACTS \
            android.permission.READ_PHONE_STATE \
            android.permission.POST_NOTIFICATIONS \
            android.permission.ACTIVITY_RECOGNITION \
            android.permission.UWB_RANGING; do
            pm grant com.google.android.gms "$perm" 2>/dev/null || true
        done
        for perm in \
            android.permission.POST_NOTIFICATIONS \
            android.permission.GET_ACCOUNTS \
            android.permission.READ_PHONE_STATE \
            android.permission.ACCESS_FINE_LOCATION \
            android.permission.ACCESS_COARSE_LOCATION; do
            pm grant com.android.vending "$perm" 2>/dev/null || true
        done
        # Restart shizuku_server so PicoBox reconnects cleanly to the new system_server
        SZ_APK=$(pm path moe.shizuku.privileged.api 2>/dev/null | sed "s/^package://")
        if [ -n "$SZ_APK" ]; then
            SZ_LIB="$(dirname "$SZ_APK")/lib/arm64/libshizuku.so"
            [ -x "$SZ_LIB" ] && su 2000 -c "$SZ_LIB" >/dev/null 2>&1 || true
        fi
    ' >/dev/null 2>&1 || true

    ok "GMS enabled! You can now launch Google Play Store or run: ./tools/gms-install.sh status"
}

cmd_status() {
    check_device_and_ksu
    step "GMS Mount & Package Status"
    printf '  boot_completed=%s  SELinux=%s  process_intercept=%s\n' \
        "$(adbs 'getprop sys.boot_completed')" \
        "$(adbs 'getenforce')" \
        "$(adbs 'getprop persist.sys.process_intercept.enable')"

    for m in /product/priv-app /product/etc/permissions /product/etc/sysconfig; do
        if ksu_m "grep -q ' $m ' /proc/1/mountinfo"; then
            ok "MOUNTED: $m"
        else
            warn "STOCK (not mounted): $m"
        fi
    done

    echo ""
    for pkg in com.google.android.gms com.android.vending com.google.android.gsf com.google.android.partnersetup; do
        local p
        p=$(adbs "pm path $pkg 2>/dev/null || true")
        if [ -n "$p" ]; then
            local dump ver flags
            dump=$(adbs "dumpsys package $pkg")
            ver=$(printf '%s\n' "$dump" | grep -m1 'versionName=' | xargs || true)
            flags=$(printf '%s\n' "$dump" | grep -E 'pkgFlags=|privatePkgFlags=' | tr '\n' ' ' | xargs || true)
            ok "$pkg ($ver)"
            printf '     %s\n     %s\n' "$p" "$flags"
        else
            warn "$pkg: not installed"
        fi
    done

    echo ""
    printf '  Google features:\n'
    adbs "pm list features | grep -i google || true" | sed 's/^/    /'
}

cmd_disable() {
    check_device_and_ksu
    step "Unmounting GMS bind-mounts from /product"
    ksu_m '
        for m in /product/etc/sysconfig /product/etc/permissions /product/priv-app; do
            if [ -e "$m/GmsCore" ] || [ -e "$m/privapp-permissions-google-swan.xml" ] || [ -e "$m/sysconfig-mtg.xml" ]; then
                umount "$m" 2>/dev/null || umount -l "$m" 2>/dev/null || true
                echo "[-] Unmounted $m"
            fi
        done
    '
    ok "Unmounted. For a 100% clean stock state, run: adb reboot"
}

cmd_clean() {
    check_device_and_ksu
    cmd_disable
    step "Removing $DEV_GMS_ROOT on device"
    ksu_m "rm -rf '$DEV_GMS_ROOT'"
    ok "Removed $DEV_GMS_ROOT"
}

case "${1:-}" in
    stage)   shift; cmd_stage "$@" ;;
    enable)  shift; cmd_enable "$@" ;;
    status)  cmd_status ;;
    disable) cmd_disable ;;
    clean)   cmd_clean ;;
    *)
        sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
        exit 2 ;;
esac
