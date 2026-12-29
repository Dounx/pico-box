#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""
Generate the ko-syms table used to patch the KernelSU LKM for a given kernel.

The CVE-2026-99491 exploit's inline KernelSU loader extracts the official
`android16-6.12_kernelsu.ko` from the manager APK and rewrites it for the
running kernel: every undefined symbol of the module is replaced by the
link-time address of the corresponding kernel symbol (read from a recovered
vmlinux), then the boot-time KASLR slide is added by ko_patch.

This script only needs:
  * a vmlinux.elf with a symbol table (e.g. produced by `vmlinux-to-elf` from
    the boot.img kernel, see tools/regenerate-payload.sh)
  * the kernelsu.ko that matches the Manager APK (official KernelSU releases
    publish `lkm-aarch64-<kmi>_kernelsu.ko`)
  * the exact `uname -r` release string of the target kernel

The output format is what `ko_patch` (inside the exploit) validates:

    # format: 1
    # kernel_release: <release>
    # symbol_count: <N>
    <name> 0x<link-address>
    ...

Usage:
    ./tools/gen-ko-syms.py --vmlinux out/vmlinux.elf \
        --lkm lkm-aarch64-android16-6.12_kernelsu.ko \
        --release 6.12.58-android16-6-maybe-dirty-4k \
        --out payload/ko-syms.txt
"""
import argparse
import subprocess
import sys


def elf_undefined(path):
    try:
        from elftools.elf.elffile import ELFFile
    except ImportError:
        sys.exit("pyelftools is required: pip3 install pyelftools")
    with open(path, "rb") as f:
        elf = ELFFile(f)
        symtab = elf.get_section_by_name(".symtab")
        if symtab is None:
            sys.exit(f"{path}: no .symtab (is this a module?)")
        names = []
        for sym in symtab.iter_symbols():
            if sym.name and sym["st_shndx"] == "SHN_UNDEF":
                names.append(sym.name)
    # The exploit appends `init_cred` itself (track_throne patch), and the
    # table must contain it as well.
    names.append("init_cred")
    return sorted(set(names))


def elf_symbols(path):
    """Read the symbol table directly with pyelftools (portable fallback
    for hosts without GNU nm, or with an LLVM nm that chokes on vmlinux)."""
    try:
        from elftools.elf.elffile import ELFFile
    except ImportError:
        sys.exit("pyelftools is required: pip3 install pyelftools")
    with open(path, "rb") as f:
        symtab = ELFFile(f).get_section_by_name(".symtab")
        if symtab is None:
            sys.exit(f"{path}: no .symtab")
        symbols = {}
        for sym in symtab.iter_symbols():
            if not sym.name:
                continue
            addr = sym["st_value"]
            if not addr:
                continue
            symbols.setdefault(sym.name, (format(addr, "x"),
                                          sym["st_info"]["type"]))
    return symbols


def nm_symbols(path):
    try:
        out = subprocess.run(["nm", path], capture_output=True, text=True,
                             check=True).stdout
    except (OSError, subprocess.CalledProcessError):
        return elf_symbols(path)
    symbols = {}
    for line in out.splitlines():
        parts = line.split()
        if len(parts) < 3:
            continue
        addr, typ, name = parts[0], parts[1], parts[2]
        try:
            int(addr, 16)
        except ValueError:
            continue
        symbols.setdefault(name, (addr, typ))
    return symbols or elf_symbols(path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--vmlinux", required=True, help="vmlinux.elf with symbols")
    ap.add_argument("--lkm", required=True, help="kernelsu.ko for the KMI")
    ap.add_argument("--release", required=True, help="exact `uname -r` string")
    ap.add_argument("--out", default="payload/ko-syms.txt")
    args = ap.parse_args()

    want = elf_undefined(args.lkm)
    syms = nm_symbols(args.vmlinux)
    missing = [w for w in want if w not in syms]
    if missing:
        sys.exit("missing symbols in vmlinux: " + ", ".join(missing))

    lines = [
        "# format: 1",
        f"# kernel_release: {args.release}",
        f"# symbol_count: {len(want)}",
    ]
    for name in want:
        lines.append(f"{name} 0x{syms[name][0]}")
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")

    print(f"[+] wrote {args.out}: {len(want)} symbols for {args.release}")
    print("[i] undefined symbols of the LKM: " + str(len(want) - 1) +
          " + init_cred")


if __name__ == "__main__":
    main()
