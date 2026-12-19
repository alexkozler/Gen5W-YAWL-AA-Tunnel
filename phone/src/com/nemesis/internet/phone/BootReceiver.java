package com.nemesis.internet.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.nemesis.internet.Settings;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if ((Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction()))
                && Settings.get(context).getBoolean(Settings.ENABLED, false)) {
            try { RelayService.start(context, "Boot or application update"); }
            catch (RuntimeException e) { Diagnostics.log(context, "Boot automatic start failed: " + e); }
        }
    }
}
