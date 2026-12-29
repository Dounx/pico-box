# Third-Party Notices

PicoBox itself is licensed under **GPL-2.0-only** (see [LICENSE](LICENSE)).
It bundles or links against the following third-party components; their
licenses and upstream sources are listed here.

## Bundled binaries / payload

| Component | Where | License | Upstream |
|---|---|---|---|
| CVE-2026-99491 exploit (`payload/exp`, and `exp_cmd` variant used by PicoBox) | `payload/exp` | GPL-2.0-only | https://github.com/woshigenm/CVE-2026-99491-FANXIAOCHAO |
| CVE-2026-143204 UAR exploit (`payload/uar`, PICO 6.3.3 profile `payload/uar-profile.json`, handoff script `payload/uar_after_root.sh`) | `payload/uar`, `payload/uar-profile.json`, `payload/uar_after_root.sh` | GPL-2.0-only | https://github.com/AwesomeHyper/CVE-2026-143204 (commit `6eb80cc`) |
| KernelSU manager APK v3.3.2 for 6.3.3 (`payload/kernelsu-6.3.3.apk`) and the KernelSU LKM embedded in its `libksud.so` | `payload/kernelsu-6.3.3.apk` | GPL-3.0 | https://github.com/tiann/KernelSU |
| KernelSU manager APK v3.3.1 for 6.4.0 (`payload/kernelsu-6.4.0.apk`) and the KernelSU LKM embedded in its `libksud.so` | `payload/kernelsu-6.4.0.apk` | GPL-3.0 | https://github.com/tiann/KernelSU |
| KernelSU LKM symbol tables (`payload/ko-syms.txt` / `payload/ko-syms-6.4.0.txt`, derived from the LKMs above) | `payload/ko-syms.txt`, `payload/ko-syms-6.4.0.txt` | GPL-3.0 | https://github.com/tiann/KernelSU |
| Shizuku APK (`payload/shizuku.apk`, v13.6.0) | `payload/shizuku.apk` | Apache-2.0 | https://github.com/RikkaApps/Shizuku |
| Shizuku client API classes (compiled from source at build time, see `third_party/shizuku-api`) | build-time | MIT | https://github.com/RikkaApps/Shizuku-API |
| Shizuku AIDL / provider prebuilt classes (`payload/shizuku/*.jar`, extracted from the Maven artifacts `dev.rikka.shizuku:aidl` / `provider` 13.1.5) | build-time | MIT (Shizuku-API) | https://repo1.maven.org/maven2/dev/rikka/shizuku/ |
| androidx.annotation jar (`payload/shizuku/androidx-annotation.jar`, annotation-only) | build-time | Apache-2.0 | https://developer.android.com/jetpack/androidx |

License texts are available in [third_party/licenses](third_party/licenses/).

## Build / runtime dependencies (not bundled)

- Android SDK build-tools / NDK (Apache-2.0 / Android NDK license)
- `vmlinux-to-elf` (GPL-3.0), `payload_dumper` (MIT) — only used by
  `tools/regenerate-payload.sh` on the host.
- `pico-cli` and `adb` — optional host tooling.

## Note on redistribution

This repository is a personal tool for PICO Space Pro devices owned or
explicitly authorized for testing. Please respect the licenses above when
redistributing the bundled binaries; in particular, KernelSU is GPL-3.0 and
the CVE-2026-99491 and CVE-2026-143204 (UAR) exploits are GPL-2.0-only.
