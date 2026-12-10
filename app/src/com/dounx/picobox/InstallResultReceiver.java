// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Receives the (optional) PackageInstaller status broadcast. */
public class InstallResultReceiver extends BroadcastReceiver {

    private static final String TAG = "PicoBoxInstall";

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999);
        String message = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i(TAG, "install status=" + status + " message=" + message);
    }
}
