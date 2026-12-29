# 6.3.3-202612171804 固件适配记录

日期：2026-12-28
目标设备：PICO Space Pro（`B3110 / swan`，SDK 36）

## 输入

| 项目 | 值 |
|---|---|
| OTA | `6.3.3-202612171804-RELEASE-user-swan-b20068-b2f932b0d3.zip` |
| OTA SHA-256 | `fd3e18d0613737727801c338cef043916b56b647219a655fdeffa1abd66bb22d` |
| OTA `post-build` | `Pico/swan/swan:16/BQ2A.260122.002-BP2A.250705.008/20261217181554:user/release-keys` |
| boot.img 内核 | `6.12.58-android16-6-maybe-dirty-4k`（KMI `android16-6.12`，4K 页） |
| 原始 `Image` SHA-256 | `0f8573522127bc9e33d93414899e31babe57ab3df3dbd23af31e62c1eb591177` |
| 恢复的 `vmlinux.elf` SHA-256 | `94658f8040b6c9d14ef85a6afbe09677d6f7e99517566b7df53feb5cbe06718f` |
| `btf.bin` SHA-256 | `a03c2466454c50749dff75f2450dbf7cdcca657290c3622eced31f88e36b73a5` |
| `config` SHA-256 | `3544d1809b025ce2807633f42ff04b31c6336883212a42ff0cbebddb88c75512` |
| KernelSU 管理器 APK（6.3.3） | `payload/kernelsu-6.3.3.apk`（v3.3.2，versionCode 32767，14,877,611 B），md5 `b3ad06ba1a5887d7434a9c69b6f7b07b`，SHA-256 `6ec8cf9be90b88328e9298702b43be42c1d12f8843c34dddf8de6bee38115790` |
| KernelSU 管理器 APK（6.4.0） | `payload/kernelsu-6.4.0.apk`（v3.3.1，versionCode 32680，13,637,206 B），md5 `c8d438ea5948522bfb5911da6ff3d91e`，SHA-256 `b4a059ace71de2fa65cc7f12b1c58d55fc23ab25e057ee4230ce779742abe450` |
| 实际加载的 KernelSU LKM（6.3.3） | v3.3.2 管理器 APK 内嵌 LKM（`kernelsu.ko`，472,256 B），SHA-256 `88dfa46395894a77bce9faeb617546a602f6b415c919c6253ffe7c8e5946ff85` |
| UAR 资产 | `payload/uar`（`72914a53…9a1e4e`）、`payload/uar-profile.json`（`0e0c3389…56a150`）、`payload/uar_after_root.sh`（`168878a2…948f95`） |

`boot.img` → 偏移 4096、长度 45,033,984 字节的 raw arm64 `Image`，由 `vmlinux-to-elf`
恢复出 130,504 个 kallsyms 符号；BTF 位于 Image 偏移 `0x1a31170`（7,027,371 字节）；
IKCFG 解压后 221,651 字节（`CONFIG_MODULE_SIG=y`，`CONFIG_MODULE_SIG_FORCE` 未开）。

## 1. CVE-2026-99491 profile

使用 `scripts/adapt.py --vmlinux vmlinux.elf --btf btf.bin --config config --release ...`
生成 `payload/profile.json`，全部字段为 `VERIFIED`，完整输出见
[adapt-6.3.3-202612171804.log](adapt-6.3.3-202612171804.log)。`adapt.py --validate` 通过。

与仓库内 6.4.0 payload 相比，共 7 个字段变化（其余字段、BTF 偏移、KCFI 哈希、结构体大小一致）：

| 字段 | 6.4.0（旧） | 6.3.3（新） |
|---|---|---|
| `sym_uhid_worker` | `0xffffffc080ec232c` | `0xffffffc080ebae30` |
| `sym_ihe_default` | `0xffffffc080d5f9e0` | `0xffffffc080d599d8` |
| `sym_inject_event` | `0xffffffc080d5ad24` | `0xffffffc080d54d1c` |
| `sym_selinux_state` | `0xffffffc082c35c48` | `0xffffffc082c34c40` |
| `sym_runqueues` | `0xffffffc082579ec0` | `0xffffffc082579e80` |
| `sym_input_dev_list` | `0xffffffc082a0c058` | `0xffffffc082a0b968` |
| `cred_site_low21` | `0x199160`（1675616） | `0x19e71c`（1697564，`prepare_creds+0x28`） |

未变化的关键字段：`sym_init_cred=0xffffffc0825c3828`、`sym_per_cpu_offset=0xffffffc08259b810`、
`kcfi_handle_events=0xb87c5ccb`、`kcfi_handler_event=0x76675260`、`input_dev_size=1592`、
`cred_req=184`、`spray_*` 默认值。

`payload/profile.json` SHA-256：`f5db62dfb73f7109d54cb3b3878c71b51193190489c271482ca2d655e14e231e`。
`profile.verified` 仍为 `0`（`adapt.py` 只对原仓库亲测 release 标 1；应用运行前校验的是 `release` 字符串）。

## 2. KernelSU ko-syms 与 UAR 资产

**最终方案（已真机验证）**：6.3.3 走 UAR（`payload/uar`，来自
`AwesomeHyper/CVE-2026-143204` commit `6eb80cc`，GPL-2.0-only；`uar_pbox` 把 handoff 脚本与
slide 文件路径改为 `/data/local/tmp/cve99491`），交接脚本 `payload/uar_after_root.sh` 启动
`pbd serve @picobox-pbd`，再执行 `exp ksu-load` 加载 KernelSU。

KernelSU 侧必须使用 **管理器 APK 内嵌 LKM**（v3.3.2，472,256 B），而不是独立 release 的
`lkm-aarch64-android16-6.12_kernelsu.ko`（v3.3.1，404,928 B）。用设备缓存
`/data/local/tmp/cve99491/cache/kernelsu.ko`（即 APK 内嵌模块）经 `tools/gen-payload.py`
解析出 242 个未定义符号 + `init_cred`，输出 **243** 个符号、`MISSING=0`：

- `payload/ko-syms.txt`：8554 B，符号数 243，SHA-256
  `3f4dc78c6088ee29e954706f20edd503f19d7e4d570b4e731079ccfcfe4d36a8`
  （旧 226 符号版本来自独立 LKM v3.3.1，已弃用；`exp ksu-load` 会报
  `ERR=symbols_missing:19` / `ko_patch failed`）。
- 用同一输入重新生成 `profile.json` 与现有文件逐字节一致（SHA-256
  `f5db62dfb73f7109d54cb3b3878c71b51193190489c271482ca2d655e14e231e`）。
- 6.4.0 数据另存为 `payload/profile-6.4.0.json`（`2ef85d4c…f6cd18`）与
  `payload/ko-syms-6.4.0.txt`（7938 B，226 符号，`bf373122…741cbe0`，沿用 6.4.0 适配时的
  独立 v3.3.1 LKM 方案），管理器 APK 为 `payload/kernelsu-6.4.0.apk`（v3.3.1）；
  `Deploy.java` 按设备构建选择映射到远程 `profile.json`/`ko-syms.txt`，并把
  `kernelsu-6.3.3.apk`（6.3.3）或 `kernelsu-6.4.0.apk`（6.4.0）映射为远程 `kernelsu.apk`。
- **管理器版本同步**：LKM 取自*已安装*的管理器 APK，因此 `KsuController.installManager()` 用
  `pm path` + `md5sum` 比较已安装 APK 与远端 `kernelsu.apk`；不一致时 `pm install -r -d`，
  若仍不一致（`pm install -d` 不能降级非 debuggable 包）则 `pm uninstall` 后重装。
  `MainActivity.oneTapRoot()` 在触发 UAR 前完成同步；`loadKernelSU()` 在加载前同步。
  实测记录见 [manager-sync-6.3.3.log](manager-sync-6.3.3.log)。

## 3. 构建与 APK 校验

构建命令（Git Bash / Windows）：

```bash
VERSION_NAME=0.2.0-swan6.3.3.202612171804 \
VERSION_CODE=6330001 \
BUILD_CHANNEL=local \
UPDATE_REPO=local/swan-6.3.3-pinned \
./build.sh
```

- 产物：`dist/PicoBox.apk`，同时另存为 `dist/PicoBox-6.3.3-202612171804.apk`（附 `.sha256`）
- SHA-256：`c1cc2f205824df8ba4bcd0715f45864719abb351572faabdac803cb277c4a301`（31,749,731 B）
- 包名 `com.dounx.picobox`，versionName `0.2.0-swan6.3.3.202612171804`，versionCode `6330001`，minSdk 34 / targetSdk 36
- `apksigner verify` 通过（APK Signature Scheme v3；debug 证书 SHA-256 `b86cbfc50730b277a6f7dc489aafbc5011a7972f388e764583b0ef961c2a245c`）
- `assets/` 含 12 个文件：`exp`、`pbd`、`uar`、`uar-profile.json`、`uar_after_root.sh`、`profile-6.3.3.json`、
  `ko-syms-6.3.3.txt`、`profile-6.4.0.json`、`ko-syms-6.4.0.txt`、`kernelsu-6.3.3.apk`、
  `kernelsu-6.4.0.apk`、`shizuku.apk`，均与 `payload/`/构建产物对应文件 md5 逐字节一致
  （两个管理器 APK 在 zip 内为 stored；可执行位由 `Deploy` 复制到设备后 `chmod 755`）
- 部署时按构建映射（6.3.3 共 9 个远端文件）：`profile-6.3.3.json`→`profile.json`、
  `ko-syms-6.3.3.txt`→`ko-syms.txt`、`kernelsu-6.3.3.apk`→`kernelsu.apk`；6.4.0 则映射
  `profile-6.4.0.json`、`ko-syms-6.4.0.txt`、`kernelsu-6.4.0.apk`
- `classes.dex` 内含版本名及 `local/swan-6.3.3-pinned`（已关闭在线更新，防止拉取 6.4.0 payload）
- `assets/pbd` 为本机 NDK r28c 重编的 aarch64 静态 ELF

`UPDATE_REPO` 固定为不存在的仓库后，应用内“检查更新”会失败且不会提供安装包；这是有意行为。

## 4. 真机验证结果（2026-12-28）

**已通过。** 设备：`B3110 / swan`，`ro.build.version.incremental=20261217181554`、
`ro.build.display.id=6.3.3`（不是 OTA 文件名里的 `202612171804`，应用同时匹配实际
incremental、日期前缀与 `display.id`）。完整日志见 [uar-6.3.3-success.log](uar-6.3.3-success.log)。

- **静态/手工验证（round6）**：UAR（`uar_pico`）一次成功，slide=`0x1366600000`，
  `handoff script done rc=0`；`pbd ping` → `PONG pbd/1.0 uid=0`；`exp ksu-load`：
  `PATCHED=243 MISSING=0 TABLE=243`、`finit_module=0 errno=0`、`module live, userspace failures=0`、
  `[+] ksu ready`、`ksu-load rc=0`；`su -c id` → `context=u:r:ksu:s0`、`CapEff=0x1ffffffffff`；
  `/proc/modules` 有 `kernelsu ... Live`。
- **PicoBox 集成验证**（UAR 全链路在 `f4671009…` 上取得；管理器同步在最终版 `c1cc2f20…` 上取得）：
  - 自动方式选择：6.3.3 识别为 UAR（`mode auto` → `Root 方式已设为: 自动 → UAR`）；
    手动 `mode exp`/`mode uar` 均可切换并持久化（`root_method` 偏好）。
  - 部署：按 6.3.3 映射 `profile-6.3.3.json`/`ko-syms-6.3.3.txt` → 远程 `profile.json`/`ko-syms.txt`，
    9 个远端文件 md5 全部校验通过，`uar`/`uar_after_root.sh`/`pbd`/`exp` 具备可执行位。
  - 一键临时 Root（`host/picobox.sh root`，内部调用 `Deploy` + `RootController.startDaemon`）：
    第 1 次尝试 UAR 在 `SB sprayed free_after=0; triggering purge` 后内核重启（概率性失败，
    boot_id 变化、无持久化）；重启后重跑 `host/setup.sh`，第 2 次尝试 **16 秒内全链路成功**：
    `handoff script done rc=0` → `PONG pbd/1.0 uid=0 pid=12009` →
    `PATCHED=243 MISSING=0` → `[+] ksu ready` → `ksu-load rc=0` → `enforce=1` →
    `kernelsu ... Live`；UI 日志 `✔ 一键临时 Root 完成`。
  - 成功后 `/system/bin/su -c id` → `uid=0(root) ... context=u:r:ksu:s0`；`pbd ping` →
    `PONG pbd/1.0 uid=0`；`PicoBox exec 'id'` 经 `su -c` 返回 `u:r:ksu:s0`；
    `ksu` 指令复检 `isKsuActive()` 为真后返回「KernelSU 已在本 boot 加载（su 可用）」，不重复执行。
  - `loadKernelSU()` 仅在 `su -c id` 输出含 `u:r:ksu:s0` 时报告成功，否则抛出带原始输出的异常；
    `PicoShellService`/`ShizukuShell` 透传 exit code（AIDL `execResult` 事务 4）。
  - 管理器 APK 版本同步（最终版 APK `c1cc2f20…a4a301` 上实测，见
    [manager-sync-6.3.3.log](manager-sync-6.3.3.log)）：已装 v3.3.2 → 「已安装（v3.3.2，与随附 APK
    一致）」；卸载管理器后 `host/picobox.sh ksu` 经 Shizuku `pm install -r -d` 成功装回 v3.3.2
    （md5 `b3ad06ba…7b07b`）；已装 v3.3.1 → 自动升级为 v3.3.2；6.4.0 方向的降级
    （v3.3.2→v3.3.1）`pm install -r -d` 报 `INSTALL_FAILED_VERSION_DOWNGRADE`，按代码路径改为
    `pm uninstall` + `pm install` 成功，期间 `su -c id`、`pbd ping` 保持可用，随后恢复为 v3.3.2。
    最终 APK 重新安装后 `/system/bin/su -c id`（`u:r:ksu:s0`）、`kernelsu ... Live`、`Enforcing`
    复检均正常；`exec 'id'` 路由与早先版本相同，未在最终版上重复执行。

> 说明：上面的 UAR 全链路一键成功（16 秒）是在 APK `f4671009…c088cbd` 上取得的；之后发现
> 仓库原 `payload/kernelsu.apk` 是 v3.3.1 而设备管理器是 v3.3.2，遂改为按构建打包两个管理器
> APK 并在应用内做 md5 同步/替换，重新构建为最终版 `c1cc2f20…a4a301`。UAR 运行逻辑
> （`runUar` / `loadKernelSU` / `retryKsuLoadViaPbd`）未改动；最终版完成了管理器同步实测与
> 已加载状态复检，UAR 全链路未在最终版上再次触发（本 boot UAR 机会已用尽，需重启重测）。

**注意**：UAR 每次运行都会消耗当前 boot 的机会；失败或重启后都需要重跑 `host/setup.sh`
（Shizuku 不自启）再试。已加载 KernelSU 的 boot 中 `pbd` 无法再把 SELinux 切回 permissive，
`retryKsuLoadViaPbd()` 会直接报错并提示重启。如果设备上已装有签名不同的旧 PicoBox，
`host/setup.sh` 会自动卸载旧版后重装（签名不同的 APK 无法覆盖安装）。
