package com.yawl.aatunnel.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.yawl.aatunnel.Settings;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Settings.get(context).getBoolean(Settings.ENABLED, false)) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            Settings.get(context).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, false).apply();
        } else if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!PresenceSetup.restore(context)) RelayService.start(context, "Boot or application update");
    }
}
