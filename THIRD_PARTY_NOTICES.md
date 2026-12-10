# Third-Party Notices

PicoBox itself is licensed under **GPL-2.0-only** (see [LICENSE](LICENSE)).
It bundles or links against the following third-party components; their
licenses and upstream sources are listed here.

## Bundled binaries / payload

| Component | Where | License | Upstream |
|---|---|---|---|
| CVE-2026-99491 exploit (`payload/exp`, and `exp_cmd` variant used by PicoBox) | `payload/exp` | GPL-2.0-only | https://github.com/woshigenm/CVE-2026-99491-FANXIAOCHAO |
| KernelSU manager APK (`payload/kernelsu.apk`, v3.3.1) and the KernelSU LKM it ships | `payload/kernelsu.apk` | GPL-3.0 | https://github.com/tiann/KernelSU |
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
the CVE-2026-99491 exploit is GPL-2.0-only.
