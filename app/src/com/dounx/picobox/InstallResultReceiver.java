// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Receives PackageInstaller session status broadcasts, launches system
 * confirmation prompts when required, and forwards final outcomes to in-app
 * listeners (such as self-update).
 */
public class InstallResultReceiver extends BroadcastReceiver {

    private static final String TAG = "PicoBoxInstall";

    public interface Listener {
        void onInstallStatus(int sessionId, int status, String rawMessage, String friendlyMessage);
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) {
            LISTENERS.add(l);
        }
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        int sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i(TAG, "install session=" + sessionId + " status=" + status + " message=" + message);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                } catch (Throwable t) {
                    Log.w(TAG, "failed to launch install confirmation", t);
                    notifyListeners(sessionId, PackageInstaller.STATUS_FAILURE,
                            t.getMessage(), "无法拉起系统安装确认窗口：" + t.getMessage());
                    return;
                }
            }
            notifyListeners(sessionId, status, message, "请在系统弹窗中确认安装更新");
            return;
        }

        notifyListeners(sessionId, status, message, describeStatus(status, message));
    }

    public static String describeStatus(int status, String rawMessage) {
        String lower = rawMessage == null ? "" : rawMessage.toLowerCase(java.util.Locale.US);
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                return "安装成功";
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                return "等待系统安装确认";
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "已取消安装";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                if (lower.contains("downgrade")) {
                    return "当前已安装版本高于目标版本，系统安装器不允许降级（请先连接 Shizuku 自动降级，或卸载后重装）";
                }
                return "安装包签名与当前应用不一致（例如本地调试签名与 CI 签名不同），请卸载旧版后重新安装";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "安装包与当前系统不兼容" + (rawMessage != null && !rawMessage.isEmpty() ? "：" + rawMessage : "");
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "安装包损坏或格式无效" + (rawMessage != null && !rawMessage.isEmpty() ? "：" + rawMessage : "");
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "设备存储空间不足，无法安装更新";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "安装被系统策略阻止" + (rawMessage != null && !rawMessage.isEmpty() ? "：" + rawMessage : "");
            default:
                if (lower.contains("update_incompatible") || lower.contains("signatures do not match")) {
                    return "安装包签名与当前应用不一致，请卸载旧版后重新安装";
                }
                if (lower.contains("version_downgrade")) {
                    return "当前已安装版本高于目标版本，请先连接 Shizuku 降级安装，或卸载后重装";
                }
                return "安装失败（code=" + status + "）"
                        + (rawMessage != null && !rawMessage.isEmpty() ? "：" + rawMessage : "");
        }
    }

    private static void notifyListeners(int sessionId, int status, String raw, String friendly) {
        for (Listener l : LISTENERS) {
            try {
                l.onInstallStatus(sessionId, status, raw, friendly);
            } catch (Throwable t) {
                Log.w(TAG, "listener error", t);
            }
        }
    }
}
