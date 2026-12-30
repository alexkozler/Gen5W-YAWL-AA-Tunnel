package com.yawl.aatunnel.hu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.yawl.aatunnel.Settings;

/** The car's Android Auto (HKMC_GPM) says that a session started or ended: the service looks for the phone, or lets it go. */
public final class AndroidAutoReceiver extends BroadcastReceiver {
    private static final String STARTED = "com.telechips.android.gpm.set";

    @Override public void onReceive(Context context, Intent intent) {
        if (!Settings.get(context).getBoolean(Settings.ENABLED, false)) return;
        Daemon.tell(STARTED.equals(intent.getAction()) ? Daemon.LOOK : Daemon.ENDED);
    }
}
