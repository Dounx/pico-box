#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Regenerate the per-firmware payload (exploit profile + KernelSU ko-syms
# table) from a full OTA package.
#
# You only need this when PICO ships a new system image (new kernel release).
# The exploit binary itself (payload/exp) is generic; the profile and the
# symbol table are build-specific.
#
#   ./tools/regenerate-payload.sh \
#       --ota /Users/you/Downloads/6.4.0-...-user-swan-....zip \
#       --release 6.12.58-android16-6-maybe-dirty-4k
#
# By default the KernelSU LKM is downloaded from the official GitHub release
# (KSU_VERSION, default v3.3.1, 226 symbols — matches payload/kernelsu-6.4.0.apk
# / 6.4.0).  For 6.3.3 the manager APK is v3.3.2 and `exp ksu-load` loads the
# LKM embedded in that APK (243 symbols), so pass that LKM explicitly with
# `--lkm <kernelsu.ko>` (e.g. copied from the device cache
# /data/local/tmp/cve99491/cache/kernelsu.ko after one successful load, or
# extracted with `ksud debug extract-binary android16-6.12_kernelsu.ko <out>`).
#
# Requirements (host):
#   - python3, pip3 (payload_dumper, pyelftools, vmlinux-to-elf)
#   - binutils `nm` (Xcode command line tools on macOS)
#   - a checkout of the exploit source (CVE-2026-99491-FANXIAOCHAO),
#     default /tmp/cve99491 ; override with --cve-repo or CVE_REPO=...
#   - ~30 GB free disk space next to the OTA (payload is ~12.6 GB)
#
# The OTA must be a full "payload.bin" style A/B OTA (what PICO ships).
set -euo pipefail

cd "$(dirname "$0")/.."
ROOT=$(pwd)

OTA=""
RELEASE=""
LKM=""
CVE_REPO="${CVE_REPO:-/tmp/cve99491}"
WORK="${WORK:-$ROOT/build/firmware}"
KSU_VERSION="${KSU_VERSION:-v3.3.1}"
KSU_KMI="${KSU_KMI:-android16-6.12}"
KEEP_WORK=0

step() { printf '\n\033[36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '\033[32m%s\033[0m\n' "$*"; }
die()  { printf '\033[31m%s\033[0m\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --ota)      OTA=${2:?missing ota zip}; shift 2 ;;
        --release)  RELEASE=${2:?missing release}; shift 2 ;;
        --lkm)      LKM=${2:?missing kernelsu.ko}; shift 2 ;;
        --cve-repo) CVE_REPO=${2:?missing path}; shift 2 ;;
        --work)     WORK=${2:?missing path}; shift 2 ;;
        --keep)     KEEP_WORK=1; shift ;;
        -h|--help)  sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown option: $1" ;;
    esac
done

[ -f "$OTA" ] || die "--ota is required"
[ -d "$CVE_REPO" ] || die "exploit checkout not found: $CVE_REPO (git clone https://github.com/woshigenm/CVE-2026-99491-FANXIAOCHAO)"
mkdir -p "$WORK"

step "Unpacking OTA payload"
if [ ! -f "$WORK/payload.bin" ]; then
    unzip -o "$OTA" payload.bin payload_properties.txt -d "$WORK" >/dev/null
fi
ls -lh "$WORK/payload.bin"

step "Extracting boot / init_boot / vendor_boot"
pip3 install --quiet payload_dumper >/dev/null 2>&1 || true
payload_dumper "$WORK/payload.bin" --out "$WORK/out" \
    --partitions boot,init_boot,vendor_boot
ls -lh "$WORK/out"

step "Extracting the raw arm64 kernel Image from boot.img"
python3 - "$WORK/out/boot.img" "$WORK/out/Image" <<'PY'
import struct, sys
src, dst = sys.argv[1], sys.argv[2]
d = open(src, "rb").read(8192)
if d[:8] != b"ANDROID!":
    sys.exit("boot.img: bad magic")
kernel_size = struct.unpack_from("<I", d, 8)[0]
header_version = struct.unpack_from("<I", d, 40)[0]
header_size = struct.unpack_from("<I", d, 20)[0]
page = 4096
if header_version >= 4 and header_size > page:
    sys.exit(f"unsupported boot header v{header_version} size {header_size}")
with open(src, "rb") as f:
    f.seek(page)
    img = f.read(kernel_size)
open(dst, "wb").write(img)
print(f"[+] wrote {dst} ({len(img)} bytes, header v{header_version})")
PY

step "Recovering vmlinux (symbols) with vmlinux-to-elf"
pip3 install --quiet vmlinux-to-elf >/dev/null 2>&1 || true
cd "$WORK/out"
[ -f vmlinux.elf ] || vmlinux-to-elf Image vmlinux.elf >/dev/null 2>&1
[ -s vmlinux.elf ] || die "vmlinux-to-elf failed"
ls -lh vmlinux.elf

step "Extracting embedded BTF"
python3 - "$WORK/out/Image" "$WORK/out/btf.bin" <<'PY'
import struct, sys
img, out = sys.argv[1], sys.argv[2]
d = open(img, "rb").read()
pos = 0
while True:
    i = d.find(b"\x9f\xeb", pos)
    if i < 0:
        sys.exit("no BTF header found in kernel Image")
    if i + 24 <= len(d):
        ver, flags = d[i + 2], d[i + 3]
        hdr_len = struct.unpack_from("<I", d, i + 4)[0]
        if ver == 1 and flags in (0, 1) and hdr_len == 24:
            type_off, type_len, str_off, str_len = struct.unpack_from(
                "<IIII", d, i + 8)
            total = hdr_len + max(type_off + type_len, str_off + str_len)
            open(out, "wb").write(d[i:i + total])
            print(f"[+] BTF at 0x{i:x}, {total} bytes")
            break
    pos = i + 1
PY

step "Extracting kernel config (IKCFG)"
python3 - "$WORK/out/Image" "$WORK/out/config" <<'PY'
import gzip, sys
img, out = sys.argv[1], sys.argv[2]
d = open(img, "rb").read()
i = d.find(b"IKCFG_ST")
if i < 0:
    sys.exit("IKCFG_ST not found")
j = d.find(b"IKCFG_ED", i)
cfg = gzip.decompress(d[i + 8:j])
open(out, "wb").write(cfg)
print(f"[+] config {len(cfg)} bytes")
PY

if [ -z "$RELEASE" ]; then
    RELEASE=$(strings "$WORK/out/boot.img" | grep -m1 -oE '[0-9]+\.[0-9]+\.[0-9]+-android[^ ]+' || true)
fi
[ -n "$RELEASE" ] || die "cannot determine kernel release; pass --release"
ok "kernel release: $RELEASE"

step "Generating the CVE-2026-99491 profile (adapt.py)"
python3 "$CVE_REPO/scripts/adapt.py" \
    --vmlinux "$WORK/out/vmlinux.elf" \
    --btf "$WORK/out/btf.bin" \
    --config "$WORK/out/config" \
    --release "$RELEASE" \
    --profile "$ROOT/payload/profile.json" \
    --out "$WORK/out/adapt" 2>&1 | tail -30
ok "payload/profile.json regenerated"

if [ -n "$LKM" ]; then
    step "Using provided kernelsu.ko"
    [ -f "$LKM" ] || die "LKM not found: $LKM"
else
    step "Downloading official kernelsu.ko ($KSU_KMI, $KSU_VERSION)"
    LKM="$WORK/lkm-aarch64-${KSU_KMI}_kernelsu.ko"
    if [ ! -f "$LKM" ]; then
        curl -sL --fail -o "$LKM" \
            "https://github.com/tiann/KernelSU/releases/download/$KSU_VERSION/lkm-aarch64-${KSU_KMI}_kernelsu.ko" \
            || die "download failed: pin another version with KSU_VERSION="
    fi
fi
ls -lh "$LKM"

step "Generating ko-syms table"
python3 "$ROOT/tools/gen-ko-syms.py" \
    --vmlinux "$WORK/out/vmlinux.elf" \
    --lkm "$LKM" \
    --release "$RELEASE" \
    --out "$ROOT/payload/ko-syms.txt"

step "Verifying payload/profile.json"
python3 "$CVE_REPO/scripts/adapt.py" --validate "$ROOT/payload/profile.json" | tail -1

step "Done"
ok "payload/profile.json + payload/ko-syms.txt now match $RELEASE"
echo "  next: ./build.sh && ./host/setup.sh"
if [ "$KEEP_WORK" = "0" ]; then
    echo "  (keeping $WORK ; delete it manually to free disk space)"
fi
