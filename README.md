# PicoBox

**PICO Space Pro（B3110 / `swan`）的临时 Root 与 KernelSU 工具箱。**

PicoBox 是一个装在头显里的 Android 应用（无 Gradle 构建、不依赖 root 安装）：它通过
[Shizuku](https://shizuku.rikka.app/) 获得 shell（uid 2000）执行通道，在设备上完成：

1. **一键临时 Root** —— 触发 [CVE-2026-99491](https://github.com/woshigenm/CVE-2026-99491-FANXIAOCHAO)
   （wacom HID UAF），拿到 `uid=0` + 全 capability，并常驻一个 root daemon（`pbd`），
   之后在应用里执行任意 root 命令；
2. **KernelSU（late-load）** —— 安装 KernelSU 管理器 APK，让漏洞在同一次运行里用本机内核
   符号表 patch 官方 `android16-6.12_kernelsu.ko` 并 `finit_module` 加载，得到
   `u:r:ksu:s0` 的 root（`su` 可用）；
3. **Root 命令台** —— 临时 Root 或 KernelSU 就绪后，直接在头显里跑命令并看输出；
4. **状态面板 / 日志** —— 设备/内核/profile/Shizuku/root/KernelSU 状态一屏可见。

> **性质：临时 root。** 不写分区、不改 boot、不持久化，重启后全部消失，设备恢复干净状态。
> 不会变砖，但 exploit 有概率触发内核 panic 重启（重新开机再试即可）。

**实测环境**：PICO Space Pro `B3110 / swan`，Android 16 (SDK 36)，PICO OS 6，内核
`6.12.58-android16-6-maybe-dirty-4k`，固件 `20261205033947`（6.4.0）。
`PicoBox.apk` 与内置 payload 已在该机型上验证：临时 Root ✅、KernelSU ✅（证据见
[docs/evidence](docs/evidence/)、截图见 [docs/images](docs/images/)）。

![PicoBox 主界面](docs/images/picobox-main.png)

临时 Root 成功后的状态面板（`pbd/1.0 uid=0`）：

![临时 Root 已启用](docs/images/picobox-rooted.png)

---

## 快速开始

### 0. 前置条件

- macOS + Android SDK（build-tools 36.1.0、platform android-36）+ NDK 28 + JDK 11+
- 头显开启 USB 调试并连接电脑（`adb devices` 能看到 `PB3110…`（示例））
- `pico-cli`（可选，本文命令用 `adb`；`pico-cli app install / shell / capture` 同样可用）

### 1. 构建

```bash
./build.sh            # 产出 dist/PicoBox.apk
```

`build.sh` 会编译 `native/pbd/pbd.c`（aarch64 静态）、编译 AIDL/Java、打包 assets、签名。

### 2. 主机侧引导（每次设备重启后都要跑一次）

```bash
./host/setup.sh       # 自动识别唯一连接的设备；也可 SERIAL=<serial> ./host/setup.sh
```

它做四件事（幂等）：

1. 安装/更新 `dist/PicoBox.apk`；
2. 安装 Shizuku（如未安装）；
3. 用 Shizuku APK 自带的 native starter 启动 Shizuku server
   （v13.6 已没有 `start.sh`，starter 是 `lib/arm64/libshizuku.so`）；
4. 给 PicoBox 写入 Shizuku 授权（`/data/user_de/0/com.android.shell/shizuku.json`）并重启
   server，最后唤醒并打开 PicoBox。

Shizuku server **不会开机自启**，所以每次重启后都要跑这条命令。之后头显里的 PicoBox 就能用了。

### 3. 在头显里使用

- **② 临时 Root** → 点「一键临时 Root」（首次会先部署 payload，约 10–20 秒）。
  成功后 ③ 区输入命令点「执行」即可；命令实际由 `pbd` 以 uid 0 执行。
- **④ KernelSU** → 点「加载 KernelSU」（会自动先装管理器），成功后 `su` 可用，
  PicoBox 的 Root 命令会自动切到 `su -c` 执行。二者每个 boot 只能选一个：
  一次 exploit 机会用掉后，另一个要重启再来。

### 4. 命令行（可选）

```bash
./host/picobox.sh status          # 让应用刷新状态
./host/picobox.sh root            # 一键临时 Root
./host/picobox.sh exec 'id; getenforce'
./host/picobox.sh ksu             # 安装管理器并加载 KernelSU
./host/picobox.sh stop | clear | reboot | log
```

实现方式是 `am start -n com.dounx.picobox/.MainActivity --es cmd ...`，与 UI 按钮走同一套逻辑。

---

## 功能与限制

| 能力 | 说明 |
|---|---|
| 临时 Root | CVE-2026-99491，`uid=0` + 全 caps，SELinux 仍是 `u:r:shell:s0`（所以读不到某些 SELinux 受保护资源，属正常） |
| Root daemon | `pbd` 常驻内存直到重启；提供 ping/exec/stop；只接受 uid 0/2000 的本地连接 |
| KernelSU | 管理器 v3.3.1 + 官方 `android16-6.12_kernelsu.ko`，按本机符号表 patch 后 late-load；`su` → `u:r:ksu:s0` |
| 持久化 | ❌ 不支持（bootloader 锁定、AVB、无法刷 boot）；重启即失效，需重新加载 |
| 整机变砖风险 | 极低：不写任何分区；最坏是内核 panic 自动重启 |

**已知会失败/需要重启的情况：**

- exploit 是概率性的：`oracle miss` / `bootstrap fire failed` 时本 boot 会留下 `PARKED`
  标记，必须重启（应用会提示，也可点「清除 PARKED 标记」但仅在**旧 boot** 的残留时有效）；
- 内核 panic：设备自动重启，等开机后重跑 `host/setup.sh` 和对应操作即可；
- profile 与内核不匹配时应用会**拒绝执行**（错配会 panic）。见下节。

## 固件适配（PICO 发新版本后）

`payload/profile.json` 和 `payload/ko-syms.txt` 是 **per-build** 的：profile 是从 boot.img 里的
vmlinux/BTF/config 推导的；ko-syms 是从 vmlinux 符号表解析 KernelSU LKM 的未定义符号。
拿到新固件的完整 OTA 包后：

```bash
./tools/regenerate-payload.sh \
  --ota /path/to/<new>-user-swan-<...>.zip \
  --release "$(adb shell uname -r | tr -d '\r')"
./build.sh
```

脚本会自动：解 payload.bin → 取 boot.img → 抽 `Image` → `vmlinux-to-elf` 恢复符号 →
抽 BTF/config → 跑 CVE 仓库的 `adapt.py` 生成 profile → 下载对应 KMI 的官方
`kernelsu.ko` → 生成 ko-syms 表。详细原理见 [docs/TECHNICAL.md](docs/TECHNICAL.md)。

> 升级系统前请先确认新固件的内核版本；`profile` 只对生成它的那个 `uname -r` 有效。

## 应用内自动升级（稳定版 / 最新版）

PicoBox 内置双通道 OTA 自更新（右上角 `⋯ → 检查更新与通道`，启动时默认自动静默检测）：

- **稳定版（`stable`）**：跟随仓库 `v*` 正式标签发布的 GitHub Release（`/releases/latest/download/update.json`），稳定可靠，推荐日常使用；
- **最新版（`latest`）**：跟随 `main` 分支每次 CI 构建自动更新的滚动预发布版本（`latest-build` tag，`/releases/download/latest-build/update.json`），适合第一时间体验新功能。

下载前自动流式校验 **SHA-256** 与包名；若当前已连接 Shizuku，更新会通过 shell 通道静默覆盖安装（也支持从最新版降级回稳定版）并自动重启 PicoBox，否则调起系统安装器完成确认安装。

### CI 持久签名配置（推荐）

Android 要求覆盖升级的新旧 APK 使用同一签名密钥。请在 GitHub 仓库的 **Settings → Secrets and variables → Actions** 中配置以下 Secrets（未配置时 CI 会回退到临时 debug keystore，跨 CI 构建无法直接覆盖安装）：

| Secret | 说明 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | 签名 keystore 文件的 Base64 编码（`base64 -i release.keystore \| tr -d '\n'`） |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore 密码 |
| `ANDROID_KEY_ALIAS` | 密钥别名（默认 `picobox`） |
| `ANDROID_KEY_PASSWORD` | 密钥密码（留空则复用 `ANDROID_KEYSTORE_PASSWORD`） |

## 排障

| 现象 | 处理 |
|---|---|
| 应用显示「Shizuku 服务未运行」 | 电脑上重跑 `./host/setup.sh`（每次开机一次） |
| 显示「未授权」 | 重跑 `host/setup.sh`，或点应用里的「授予权限」并在 Shizuku 弹窗允许 |
| 一键 Root 报 `PARKED` | 本 boot 已试过，重启设备 → `host/setup.sh` → 再试 |
| 一键 Root 报 `oracle miss` 后无 root | 同上；exploit 概率性，通常 1–3 次内成功 |
| 加载 KernelSU 报 `ERR=symbols_missing:N` | ko-syms 与内核/LKM 不匹配，重跑 `tools/regenerate-payload.sh` |
| 加载 KernelSU 报 `finit_module=... errno=...` | 多为 KMI/签名不匹配；确认 payload 的 KMI（`android16-6.12`）与固件一致 |
| 设备 panic 重启 | 正常保护，开机后重来；不影响数据 |
| 想彻底恢复 | 重启即可（不写分区、无持久化） |

## 目录结构

```
pico-box/
├── app/                     # Android 应用（Java、AIDL、Manifest）
│   └── src/com/dounx/picobox/
│       ├── MainActivity.java        # UI + 主机指令入口
│       ├── ShizukuShell.java        # Shizuku user service 绑定与 exec
│       ├── PicoShellService.java    # 跑在 shell(2000) 的 user service
│       ├── IPicoShell.aidl          # 两者之间的 AIDL
│       ├── Deploy.java              # assets → /data/local/tmp/cve99491
│       ├── RootController.java      # 临时 Root / pbd / KSU 加载逻辑
│       └── KsuController.java       # KernelSU 管理器安装/查询
├── native/pbd/pbd.c         # root daemon（static aarch64）
├── payload/                 # 内置 payload（exp、profile、ko-syms、KernelSU/Shizuku APK、Shizuku API jars）
├── third_party/shizuku-api/ # Shizuku API 源码（MIT，构建时编译）
├── host/setup.sh            # 主机侧引导
├── host/picobox.sh          # 主机侧命令助手
├── tools/                   # 新固件 payload 再生成脚本
├── docs/                    # 技术文档、验证日志、截图
├── build.sh                 # 无 Gradle 构建（aapt2/javac/d8/zipalign/apksigner）
└── dist/PicoBox.apk         # 构建产物
```

## 架构一句话版

```
PicoBox(uid 10xxx) --bindUserService--> Shizuku user service(uid 2000, u:r:shell:s0)
        │                                        │
        │ am start --es cmd ...                  ├─ 部署 payload 到 /data/local/tmp/cve99491
        │                                        ├─ 跑 exp → uid 0 + 全 caps
        │                                        │     └─ 收尾 exec 成 pbd(root daemon) ─┐
        │                                        └─ 或跑 exp --ksu → finit_module kernelsu.ko
        └── AIDL exec() ←───────────────────────────────┘ pbd exec / su -c 返回输出
```

## 风险与合规

- 仅用于**你拥有或已获得书面授权的设备**；Root/内核 exploit 属于高风险操作。
- 临时 root 与 KernelSU 都是**内存态**，不写 boot/system/vendor/recovery，不修改 AVB；
  重启即恢复。测试期间设备未出现数据损坏。
- 内置的 exploit 二进制、KernelSU APK/LKM、Shizuku APK 等第三方组件分别来自
  [woshigenm/CVE-2026-99491-FANXIAOCHAO](https://github.com/woshigenm/CVE-2026-99491-FANXIAOCHAO)（GPL-2.0-only）、
  [tiann/KernelSU](https://github.com/tiann/KernelSU)（GPL-3.0）、
  [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0）；
  Shizuku 客户端 API 来自 [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（MIT）。
  本项目自身代码为 GPL-2.0-only。详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 验证记录

- [docs/evidence/app-runs.log](docs/evidence/app-runs.log)：PicoBox 内完成的临时 Root 与 KernelSU 加载日志
- [docs/evidence/ksu-late-load-success.log](docs/evidence/ksu-late-load-success.log)：手工复核 KernelSU late-load
- [docs/evidence/shizuku-spike-result.md](docs/evidence/shizuku-spike-result.md)：Shizuku 执行通道验证报告
- 截图：[docs/images/picobox-main.png](docs/images/picobox-main.png)、[docs/images/picobox-rooted.png](docs/images/picobox-rooted.png)、[docs/images/picobox-log.png](docs/images/picobox-log.png)
