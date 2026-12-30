package com.yawl.aatunnel.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import com.yawl.aatunnel.Settings;

/**
 * The foreground service: its notification stands while a link is up, and while the phone looks for the car without
 * Android's companion watcher (CarPresenceService). The work itself is CarLink's. Everything here is on the main thread.
 */
public final class RelayService extends Service {
    private static final String CHANNEL = "yawl_aa_tunnel";
    private static final String STOP = "com.yawl.aatunnel.phone.STOP";
    private static final String WAKE_REASON = "wake_reason";
    /** A search that nothing else ends: no event says that no car will come. */
    private static final long SEARCH_MS = 120000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static RelayService instance;
    private static boolean linked;

    private boolean searching;
    private final Runnable searchOver = () -> {
        Diagnostics.log(this, "No car found; automatic startup remains enabled");
        stopSelf();
    };

    /** Looks for the car. */
    static void start(Context context, String reason) {
        try {
            context.startForegroundService(new Intent(context, RelayService.class).putExtra(WAKE_REASON, reason));
        } catch (RuntimeException e) { Diagnostics.log(context, "Relay start failed (" + reason + "): " + e); }
    }

    /** Switches everything off. */
    static void stop(Context context) {
        Settings.get(context).edit().putBoolean(Settings.ENABLED, false).apply();
        PresenceSetup.stop(context);
        CarLink.end();
        if (instance != null) instance.stopSelf(); // one that is only starting sees the setting
        LinkState.idle(context);
    }

    /** The car's Bluetooth is gone, or the companion watcher took over: nothing to look for here. */
    static void stopSearch() {
        if (instance != null && !linked) instance.stopSelf();
    }

    /** From CarLink: a link came up or ended. */
    static void linked(Context context, boolean up) {
        MAIN.post(() -> {
            linked = up;
            if (instance != null) { instance.settle(); return; }
            if (!up) return;
            try { context.startForegroundService(new Intent(context, RelayService.class)); }
            catch (RuntimeException e) { Diagnostics.log(context, "Link without a foreground service: " + e); }
        });
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stop(this); return START_NOT_STICKY; }
        instance = this;
        startForeground(1, notification());
        LinkState.notifyWith(() -> getSystemService(NotificationManager.class).notify(1, notification()));
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false)) { stopSelf(); return START_NOT_STICKY; }
        String reason = intent == null ? "service restarted" : intent.getStringExtra(WAKE_REASON);
        if (reason != null) {
            searching = true;
            CarLink.hold(this, RelayService.class);
            CarLink.call(this, reason);
        }
        settle();
        return searching ? START_STICKY : START_NOT_STICKY;
    }

    private void settle() {
        MAIN.removeCallbacks(searchOver);
        if (linked) return;
        if (!searching) { stopSelf(); return; }
        // Without the companion watcher the search lasts for as long as the chosen car's Bluetooth is connected.
        boolean carConnected = !Settings.get(this).getString(Settings.AUTO_CAR, "").isEmpty()
                && Settings.get(this).getBoolean(Settings.AUTO_CAR_CONNECTED, false);
        if (!carConnected || PresenceSetup.managed(this)) MAIN.postDelayed(searchOver, SEARCH_MS);
    }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Internet link", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, RelayService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(getApplicationInfo().icon).setContentTitle("YAWL AA Tunnel")
                .setContentText(LinkState.now().title).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Disable auto-connect", stop).build()).build();
    }

    @Override public void onDestroy() {
        MAIN.removeCallbacks(searchOver);
        LinkState.notifyWith(null);
        instance = null;
        if (searching) CarLink.release(RelayService.class);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
