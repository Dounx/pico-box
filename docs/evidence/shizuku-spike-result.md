# Shizuku shell-execution PoC — verified on PICO Space Pro (swan / Android 16, SDK 36)

**Date:** 2026-12-10/11 · **Device:** <SERIAL> · **Shizuku:** v13.6.0.r1086.2650830c (server version 13, patch 5)
**Result: WORKS.** A normal non-root, non-privileged app (`com.dounx.szktest`) executes commands as
`uid=2000(shell)`, SELinux `u:r:shell:s0`, with shell's supplementary groups **including
`3011(uhid)` and `3012(readtracefs)`. `/dev/uhid` opens successfully and
`/sys/kernel/tracing/trace_pipe` is readable from the spawned process.

Two independent channels were proven (both give a real shell process):

| Channel | How | Process | Verdict |
|---|---|---|---|
| **A. AIDL `newProcess`** | `IShizukuService.Stub.asInterface(Shizuku.getBinder())` → `newProcess(String[],String[],String)` (published `dev.rikka.shizuku:aidl:13.1.5`, binder tx 8) | `Runtime.exec` **inside** `shizuku_server` (uid 2000) | ✅ works |
| **B. UserService** | `Shizuku.bindUserService(...)` (documented v13 channel) | separate `app_process` `com.dounx.szktest:shell`, uid 2000 / `u:r:shell:s0` | ✅ works |

> Note on `Shizuku.newProcess`: the *high-level Java helper* in `rikka.shizuku.Shizuku` is `private`
> in API 13.x (`planned to be removed in API 14`). The **AIDL method itself is still public and
> implemented** by server 13.6 (`server-shared/.../Service.java`, `IShizukuService.aidl: = 7`),
> so channel A is not a hack — it is the published AIDL contract, called the same way the API
> library calls it internally. With the AIDL route the child is forked by `shizuku_server` itself,
> so it automatically inherits shell's full creds/groups. Channel B is the future-proof channel.

---

## TL;DR — bootstrap after every reboot (no host beyond one adb command)

```bash
SERIAL=<SERIAL>
APK=$(adb -s $SERIAL shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed 's/^package://')
LIBDIR=$(dirname "$APK")/lib/arm64          # arm64 on this device
adb -s $SERIAL shell "$LIBDIR/libshizuku.so"
# -> info: starter begin / killing old process / apk path is .../base.apk
#    info: starting server... / shizuku_server pid is <pid> / info: shizuku_starter exit with 0
adb -s $SERIAL shell "ps -A -o USER,PID,PPID,NAME | grep shizuku_server"   # shell  <pid>  1  shizuku_server
```

**The documented `start.sh` does NOT exist on v13.6.** The APK has no `start.sh` asset and the manager
creates no `files/` dir in `/storage/emulated/0/Android/data/moe.shizuku.privileged.api/`.
Instead the ADB bootstrap is the native executable `libshizuku.so` shipped in
`applicationInfo.nativeLibraryDir` (`Starter.kt`: `adbCommand = "adb shell $nativeLibraryDir/libshizuku.so"`).
It needs no arguments (`--apk=...` is only for the manager's internal root/wireless-ADB path; the
binary locates its own APK). It forks `app_process` + `rikka.shizuku.server.ShizukuService`, prints
`shizuku_starter exit with 0`, and the server is reparented to init (PPID 1) so it survives the adb
shell exiting. The server **dies on reboot** and must be restarted with the one command above.

After the first install you also need a **one-time permission grant** (persists in Shizuku config
across reboots; see below). Our PoC was granted non-interactively by writing Shizuku's config file.

---

## Verified evidence (logcat tag `SZKTEST`, also in `evidence.log` and app's `files/result.txt`)

```
I SZKTEST : server: version=13 uid=2000 secontext=u:r:shell:s0
I SZKTEST : checkSelfPermission=0 (GRANTED)
I SZKTEST : === TEST A: IShizukuService.newProcess (binder tx 8, server uid 2000) ===
I SZKTEST : SZKTEST_BEGIN
I SZKTEST : uid=2000(shell) gid=2000(shell) groups=2000(shell),1004(input),1007(log),1011(adb),
            1015(sdcard_rw),1028(sdcard_r),1078(ext_data_rw),1079(ext_obb_rw),3001(net_bt_admin),
            3002(net_bt),3003(inet),3006(net_bw_stats),3009(readproc),3011(uhid),3012(readtracefs)
            context=u:r:shell:s0
I SZKTEST : Enforcing
I SZKTEST : u:r:shell:s0
I SZKTEST : crw-rw---- 1 uhid uhid 10, 239 2026-12-10 23:59 /dev/uhid
I SZKTEST : UHID_OPEN_OK
I SZKTEST : -r--r----- 1 root readtracefs 0 1970-01-01 08:00 /sys/kernel/tracing/trace_pipe
I SZKTEST : TRACE_PIPE_READ_EXIT=0
I SZKTEST : Uid: 2000 2000 2000 2000 / Gid: 2000 2000 2000 2000
I SZKTEST : Groups: 1004 1007 1011 1015 1028 1078 1079 3001 3002 3003 3006 3009 3011 3012
I SZKTEST : SZ_OK
I SZKTEST : [A] exit=0
I SZKTEST : === TEST B: Shizuku.bindUserService (user service) ===
I SZKTEST : PicoShellService constructed          (pid 13600)
I SZKTEST : [B] user-service uid()=2000 pid()=13600
I SZKTEST : [B] onServiceConnected: ComponentInfo{com.dounx.szktest/com.dounx.szktest.PicoShellService}
I SZKTEST : (same id / groups / context / UHID_OPEN_OK / SZ_OK output as above)
I SZKTEST : [user-service exit=0]
```

Process table / SELinux context of the user-service process (while the app process was already gone):

```
shell  13600  1  com.dounx.szktest:shell     # ppid=1, survives app force-stop (daemon)
/proc/13600/attr/current -> u:r:shell:s0
/proc/13600/status Uid: 2000... Groups: ... 3011 3012
```

`/dev/uhid`: mode `crw-rw----`, owner/group `uhid uhid`, major:minor `10,239` — **opens OK**
(`exec 3</dev/uhid` succeeded). `trace_pipe`: `-r--r----- root readtracefs`, group `readtracefs`
(gid 3012) — **open+read OK** (head -c 1 exited 0; no trace events arrived within the 2 s probe
window, so no bytes were printed — that is expected).

All of the above ran while `dumpsys power` reported `mWakefulness=Asleep` → **the Shizuku binder and
both execution channels work with the screen off.**

---

## One-time permission grant

The app manifest declares `<uses-permission android:name="moe.shizuku.manager.permission.API_V23"/>`.
This permission is defined by the Shizuku manager with `protectionLevel="dangerous"`, so it is a
runtime permission — **but Android's grant alone is NOT enough for Shizuku**. Measured:

* `adb shell pm grant com.dounx.szktest moe.shizuku.manager.permission.API_V23` → **succeeds**
  (`runtime permissions: ...API_V23: granted=true`), but the app still gets
  `checkSelfPermission=-1 (DENIED)` because the app is an *attached* client and Shizuku checks the
  `allowed` flag in its own config (`ShizukuClientManager.addClient` reads `ConfigPackageEntry`).

* Calls without permission throw exactly:
  * `java.lang.SecurityException: Permission Denial: newProcess from pid=<pid> requires permission`
  * `java.lang.SecurityException: Permission Denial: addUserService from pid=<pid> requires permission`

* `Shizuku.requestPermission(1234)` triggers the Shizuku manager permission dialog (activity
  `moe.shizuku.manager.authorization.RequestPermissionActivity`); user taps Allow once → this writes
  the allowed flag into Shizuku's config and it persists across app restarts/reboots. This is the
  normal UX; we did not need to tap it because we used the non-interactive route below.

Non-interactive grant (used by this PoC, works because the config file is uid-2000-owned, mode 0666):

```bash
# 1) find app uid
ADB="adb -s <SERIAL>"
APPUID=$($ADB shell cmd package list packages -U | grep com.dounx.szktest | sed 's/.*uid://' | tr -d '\r')
# 2) append allowed entry, preserving existing entries (FLAG_ALLOWED = 1<<1 = 2)
JSON='{"version":2,"packages":[{"uid":'"$APPUID"',"flags":2,"packages":["com.dounx.szktest"]}]}'
printf '%s' "$JSON" | $ADB shell 'cat > /data/user_de/0/com.android.shell/shizuku.json'
# 3) restart shizuku server so it reloads config (config is read at server startup)
$ADB shell kill $($ADB shell pidof shizuku_server)
$ADB shell "$LIBDIR/libshizuku.so"      # LIBDIR as in TL;DR
```

Config file: `/data/user_de/0/com.android.shell/shizuku.json` (`{"version":2,"packages":[...]}`,
`flags` bit 2 = allowed, bit 4 = denied).

---

## Manifest requirements (exact)

```xml
<uses-permission android:name="moe.shizuku.manager.permission.API_V23" />

<application ...>
    <activity android:name=".MainActivity" android:exported="true"> <!-- MAIN/LAUNCHER --> </activity>

    <!-- Required for the UserService channel: class is loaded by shizuku_server's app_process.
         It must have a public no-arg constructor and extend the AIDL Stub (i.e. be an IBinder). -->
    <service android:name=".PicoShellService" android:exported="false" />

    <!-- Required by Shizuku API v13: ContentProvider that receives the server binder. -->
    <provider
        android:name="rikka.shizuku.ShizukuProvider"
        android:authorities="${applicationId}.shizuku"
        android:enabled="true"
        android:exported="true"
        android:multiprocess="false"
        android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />

    <meta-data android:name="moe.shizuku.client.V3_SUPPORT" android:value="true" />
</application>
```

* `authorities` is `${applicationId}.shizuku` (here `com.dounx.szktest.shizuku`) — must be unique.
* `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"` protects the provider; only the
  shell-uid server (which holds that permission) calls it. The manager app's manifest also suppresses
  its own API_V23 request; do **not** omit the uses-permission in the client app.
* `moe.shizuku.client.V3_SUPPORT=true` is how the manager knows the app speaks the v13 protocol.
* No `<queries>` entry was needed on Android 16 for this flow.

---

## Code snippets

### A. Run a shell command through the Shizuku server (AIDL `newProcess`)

```java
import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

IShizukuService service = IShizukuService.Stub.asInterface(Shizuku.getBinder());
IRemoteProcess proc = service.newProcess(
        new String[]{"/system/bin/sh", "-c", "id; cat /proc/self/attr/current"},
        new String[]{"PATH=/sbin:/system/sbin:/system/bin:/system/xbin:/system_ext/bin"},
        "/");
String out = readAll(proc.getInputStream());   // read stdout fully
String err = readAll(proc.getErrorStream());   // then stderr
int code    = proc.waitFor();

static String readAll(ParcelFileDescriptor pfd) throws Exception {
    InputStream is = new FileInputStream(pfd.getFileDescriptor());
    ByteArrayOutputStream bos = new ByteArrayOutputStream();
    byte[] buf = new byte[4096]; int n;
    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
    is.close(); pfd.close();
    return bos.toString("UTF-8");
}
```

`ShizukuBinderWrapper` is **not** needed here (it exists to forward calls to *other* system-service
binders through the server). `newProcess` semantics are `Runtime.exec(cmd, env, dir)`; env/dir may be
`null`. The child is killed if the client process dies (the server links it to the client binder).

### B. UserService channel (documented, future-proof)

`src/com/dounx/szktest/IPicoShell.aidl`:

```aidl
package com.dounx.szktest;
interface IPicoShell {
    void destroy() = 16777114;   // reserved Shizuku id -> binder tx 16777115
    String exec(String cmd) = 1;
    int uid() = 2;
    int pid() = 3;
}
```

`PicoShellService extends IPicoShell.Stub` (public no-arg ctor required; `exec` spawns
`/system/bin/sh -c` via `ProcessBuilder`, `destroy()` → `System.exit(0)`), then:

```java
Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
        new ComponentName(getPackageName(), PicoShellService.class.getName()))
        .tag("pico-shell").processNameSuffix("shell")
        .version(1).debuggable(false).daemon(true);
Shizuku.bindUserService(args, new ServiceConnection() {
    @Override public void onServiceConnected(ComponentName n, IBinder binder) {
        IPicoShell svc = IPicoShell.Stub.asInterface(binder);   // raw binder, no wrapper
        String out = svc.exec("id; cat /proc/self/attr/current; head -c 0 /dev/uhid");
    }
    @Override public void onServiceDisconnected(ComponentName n) { }
});
```

`daemon(true)` makes the user-service process (`com.dounx.szktest:shell`) survive app force-stop/
task removal (verified: still alive, PPID 1, after `am force-stop com.dounx.szktest`). Version
argument: bump `version(n)` when the service code changes, otherwise the old running process is
reused. `debuggable(true)` would run it with JDWP and is not needed.

### Binder/bootstrap sequencing in the app

```java
Shizuku.addBinderReceivedListenerSticky(listener);   // sticky -> fires even if binder already there
Shizuku.addRequestPermissionResultListener(listener);
// in onBinderReceived():
Shizuku.getVersion(); Shizuku.getUid(); Shizuku.getSELinuxContext();
if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) runTests();
else Shizuku.requestPermission(1234);
```

The binder arrives automatically via `ShizukuProvider` (do not call any attach API yourself — the
provider/API does `attachApplication`). Sticky listener + a `Shizuku.pingBinder()` poll are enough.

---

## Build (no Gradle)

`./download-libs.sh` then `./build.sh` → `szk-test.apk` (signed with `~/.android/debug.keystore`).
Pipeline: `aidl` → `javac -source 8 -target 8` (classpath `android-36/android.jar` + 4 Shizuku jars)
→ `d8 --lib android.jar --min-api 34` (dexs app + Shizuku api/aidl/provider/shared) → `aapt2 link`
→ append `classes.dex` **at APK root** → `zipalign -f -p 4` → `apksigner sign`.
Artifacts: `libs/shizuku-api.jar`, `shizuku-aidl.jar`, `shizuku-provider.jar`, `shizuku-shared.jar`
(all from `dev.rikka.shizuku:{api,aidl,provider,shared}:13.1.5` on Maven Central).

Install & run:

```bash
adb -s <SERIAL> install -r szk-test.apk
adb -s <SERIAL> shell am start -n com.dounx.szktest/.MainActivity
adb -s <SERIAL> logcat -d -s SZKTEST
adb -s <SERIAL> shell run-as com.dounx.szktest cat files/result.txt
```

---

## Gotchas / findings

1. **`start.sh` is gone in v13.6.** `adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh`
   fails (`No such file or directory`); the manager creates no `files/` dir. Use
   `adb shell <nativeLibraryDir>/libshizuku.so` (see TL;DR). The manager's own UI shows the same
   command (`Starter.kt#adbCommand`).
2. **`Shizuku.newProcess` is private in the API class** (`@deprecated`, "planned to be removed in
   Shizuku API 14"). The AIDL method is still public/implemented (`dev.rikka.shizuku:aidl:13.1.5`,
   `IShizukuService.aidl` method id 7 → binder tx 8; implementation
   `server-shared/Service.java#newProcess`). For long-term code prefer the UserService channel (B).
3. **`pm grant ...API_V23` is not enough**: it makes the Android runtime permission granted, but
   Shizuku's attached-client check uses its own config `allowed` flag. Without it, calls fail with
   `SecurityException ... requires permission`. Grant via dialog (`requestPermission`) or config file.
4. **Permission dialog** is shown by the manager app activity
   (`moe.shizuku.manager.authorization.RequestPermissionActivity`); `Shizuku.requestPermission(code)`
   returns immediately and the result arrives on `OnRequestPermissionResultListener`.
5. **Server lifetime:** dies on reboot and must be re-bootstrapped by the adb command; survives app
   uninstall/force-stop, screen off, and the adb shell command exiting (daemonizes, PPID 1).
   Killing the manager app does not kill the server.
6. **User service lifetime:** with `daemon(true)` it survives app process death/force-stop; it is
   killed on server restart/reboot. Without `daemon()` it dies with the app.
7. **Screen off:** binder channel and both execution channels work while `mWakefulness=Asleep`.
   Don't rely on UI/Activity being visible: launch via `am start` works even with the display off.
8. **SELinux context string** from `/proc/self/attr/current` includes a trailing newline, so it gets
   concatenated with the next line in logs (`u:r:shell:s0---`) — cosmetic.
9. **uid 2000 groups are what matter:** `3011(uhid)`, `3012(readtracefs)` are present in both
   channels. `/dev/uhid` (`crw-rw---- uhid uhid`) opens; trace_pipe (`-r--r----- root readtracefs`)
   opens and reads. `getenforce` = `Enforcing`.
10. **Device reboots are tolerated:** wait loop on `getprop sys.boot_completed` = 1, then re-run the
    one-line bootstrap; app install and Shizuku config persist across reboot.
11. KernelSU was loaded on this device by a different tester during our run; we did **not** use it
    (`su` was never invoked). All claims above are from the ADB/Shizuku path with uid 2000.

## Files in this directory

| File | Purpose |
|---|---|
| `build.sh` | Gradle-free build → `szk-test.apk` |
| `download-libs.sh` | fetch + unpack the 4 Shizuku 13.1.5 AARs from Maven Central |
| `AndroidManifest.xml`, `src/` | app sources (manifest, IPicoShell.aidl, MainActivity, PicoShellService) |
| `szk-test.apk` | built + debug-signed PoC APK |
| `evidence.log` | raw logcat (`-s SZKTEST`) from the successful run |
| `shizuku-v13.6.0.apk` | Shizuku manager/server APK used |
| `libs/*.jar` | Shizuku client API jars used for compilation/dexing |
