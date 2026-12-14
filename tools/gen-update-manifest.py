#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-only
"""Generate PicoBox OTA update manifest (update.json) and release notes."""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import subprocess
from pathlib import Path


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def run_git(args: list[str]) -> str:
    try:
        out = subprocess.check_output(
            ["git", *args],
            stderr=subprocess.DEVNULL,
            text=True,
        )
        return out.strip()
    except Exception:
        return ""


def generate_notes(channel: str, tag: str, version_name: str, commit: str) -> str:
    if channel == "stable":
        prev_tag = run_git(["describe", "--tags", "--abbrev=0", "--match", "v*", "HEAD^"])
        if prev_tag:
            log = run_git(["log", f"{prev_tag}..HEAD", "--pretty=format:- %s (%h)", "--no-merges", "-n", "30"])
            header = f"PicoBox {tag} 稳定版更新内容（自 {prev_tag} 起）："
        else:
            log = run_git(["log", "HEAD", "--pretty=format:- %s (%h)", "--no-merges", "-n", "15"])
            header = f"PicoBox {tag} 稳定版："
        return f"{header}\n{log}" if log else f"PicoBox {tag} 稳定版发布。"

    # Latest rolling channel (main branch)
    log = run_git(["log", "HEAD", "--pretty=format:- %s (%h)", "--no-merges", "-n", "10"])
    header = f"PicoBox 最新版自动构建 {version_name}"
    if commit:
        header += f" ({commit})"
    return f"{header}\n\n最近提交：\n{log}" if log else header


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate PicoBox update.json manifest")
    parser.add_argument("--channel", required=True, help="Update channel: stable | latest | prerelease")
    parser.add_argument("--tag", required=True, help="GitHub Release tag (e.g. v0.3.0 or latest)")
    parser.add_argument("--version-name", required=True, help="Android versionName")
    parser.add_argument("--version-code", required=True, type=int, help="Android versionCode")
    parser.add_argument("--commit", default="", help="Short git commit SHA")
    parser.add_argument("--published-at", default="", help="ISO-8601 UTC timestamp")
    parser.add_argument("--repo", default="Dounx/pico-box", help="GitHub owner/repo")
    parser.add_argument("--apk", required=True, help="Path to signed APK")
    parser.add_argument("--out", required=True, help="Output path for update.json")
    parser.add_argument("--notes-out", default="", help="Optional output path for markdown release notes")
    parser.add_argument("--notes", default="", help="Optional explicit release notes")
    args = parser.parse_args()

    apk_path = Path(args.apk)
    if not apk_path.is_file():
        raise SystemExit(f"APK not found: {apk_path}")

    commit = args.commit or run_git(["rev-parse", "--short=7", "HEAD"])
    published_at = args.published_at or dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    notes = args.notes.strip() if args.notes else generate_notes(args.channel, args.tag, args.version_name, commit)
    apk_name = apk_path.name
    apk_size = apk_path.stat().st_size
    apk_sha256 = sha256_file(apk_path)

    manifest = {
        "schema": 1,
        "channel": args.channel,
        "tag": args.tag,
        "versionName": args.version_name,
        "versionCode": args.version_code,
        "commit": commit,
        "publishedAt": published_at,
        "apkName": apk_name,
        "apkUrl": f"https://github.com/{args.repo}/releases/download/{args.tag}/{apk_name}",
        "apkSize": apk_size,
        "sha256": apk_sha256,
        "notes": notes,
    }

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    if args.notes_out:
        notes_path = Path(args.notes_out)
        notes_path.parent.mkdir(parents=True, exist_ok=True)
        md = (
            f"{notes}\n\n"
            f"---\n"
            f"- **版本**: `{args.version_name}` (`versionCode={args.version_code}`)\n"
            f"- **通道**: `{args.channel}`\n"
            f"- **提交**: `{commit or 'unknown'}`\n"
            f"- **SHA-256**: `{apk_sha256}`\n"
        )
        notes_path.write_text(md, encoding="utf-8")

    print(
        f"Generated {out_path}: channel={args.channel} tag={args.tag} "
        f"version={args.version_name} ({args.version_code}) sha256={apk_sha256[:12]}..."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
