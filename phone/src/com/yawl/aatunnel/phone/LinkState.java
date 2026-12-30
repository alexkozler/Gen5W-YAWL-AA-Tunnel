package com.yawl.aatunnel.phone;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.yawl.aatunnel.Settings;

/** What the link does now. The app's window and the notification show it, and are told when it changes. */
final class LinkState {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile LinkState now = new LinkState("Relay off", "Enable automatic relay to connect to the car.", "", "", false);
    private static Runnable window, notification; // main thread only

    final String title, detail, local, car;
    final boolean connected;

    private LinkState(String title, String detail, String local, String car, boolean connected) {
        this.title = title; this.detail = detail; this.local = local; this.car = car; this.connected = connected;
    }

    static LinkState now() { return now; }

    static void set(Context context, String title, String detail) { set(context, title, detail, "", "", false); }

    static synchronized void set(Context context, String title, String detail, String local, String car, boolean connected) {
        LinkState was = now;
        if (was.title.equals(title) && was.detail.equals(detail) && was.local.equals(local) && was.car.equals(car)
                && was.connected == connected) return;
        now = new LinkState(title, detail, local, car, connected);
        Diagnostics.log(context, title + ": " + detail);
        MAIN.post(() -> {
            if (window != null) window.run();
            if (notification != null) notification.run();
        });
    }

    /** No search and no link. */
    static void idle(Context context) {
        if (Settings.get(context).getBoolean(Settings.ENABLED, false)) set(context, "Automatic relay enabled", "Waiting for the car to connect.");
        else set(context, "Relay off", "Enable automatic relay to connect to the car.");
    }

    static void showIn(Runnable changed) { window = changed; }
    static void notifyWith(Runnable changed) { notification = changed; }
}
