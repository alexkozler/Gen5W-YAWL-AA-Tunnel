package com.nemesis.internet.hu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import com.nemesis.internet.Settings;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                && Settings.get(context).getBoolean(Settings.ENABLED, false)
                && VpnService.prepare(context) == null) InternetService.start(context);
    }
}
