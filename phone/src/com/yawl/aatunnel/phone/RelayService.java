package com.yawl.aatunnel.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import com.genymobile.gnirehtet.relay.RelaySession;
import com.genymobile.gnirehtet.relay.SocketBinder;
import com.yawl.aatunnel.Protocol;
import com.yawl.aatunnel.Settings;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;
import java.nio.channels.SocketChannel;

/** Cellular relay. A phone can initiate the Wi-Fi socket or accept it from the HU. */
public final class RelayService extends Service {
    private static final String CHANNEL = "yawl_aa_tunnel";
    private static final String STOP = "com.yawl.aatunnel.phone.STOP";
    private static final String WAKE_REASON = "wake_reason";
    private static final String HANDOFF = "com.yawl.aatunnel.phone.HANDOFF";
    private static final long IDLE_WINDOW_MS = 120000;
    private static WifiRelayDiscovery.Link pending;
    private static long pendingSince;
    static volatile String status = "Relay off";
    static volatile String detail = "Start sharing to inspect the Wi-Fi connection.";
    static volatile String wifiIp = "";
    static volatile String headUnitIp = "";
    static volatile boolean running;
    static volatile boolean connected;
    private static volatile boolean managedForeground;

    private volatile boolean active;
    private volatile Network cellular;
    private volatile WifiRelayDiscovery discovery;
    private volatile SocketChannel tunnel;
    private volatile long idleDeadline;
    private boolean companionSession;
    private ConnectivityManager networks;
    private volatile boolean requestRegistered;
    private boolean wifiCallbackRegistered;
    private PowerManager.WakeLock discoveryWake;

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            if (active) wakeDiscovery("Wi-Fi network available", 45000);
        }
        @Override public void onLinkPropertiesChanged(Network network, android.net.LinkProperties properties) {
            if (active && properties.getLinkAddresses().size() > 0) wakeDiscovery("Wi-Fi address changed", 45000);
        }
    };

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            if (active && requestRegistered) {
                cellular = network;
                log("Cellular network available: " + network);
            }
        }
        @Override public void onLost(Network network) {
            if (network.equals(cellular)) { cellular = null; log("Cellular network lost: " + network); }
        }
    };

    static void start(Context context) { start(context, "App start"); }
    static void start(Context context, String reason) {
        try {
            context.startForegroundService(new Intent(context, RelayService.class).putExtra(WAKE_REASON, reason));
        } catch (RuntimeException e) { Diagnostics.log(context, "Relay automatic start failed (" + reason + "): " + e); }
    }

    static synchronized boolean busy() {
        if (pending != null && SystemClock.elapsedRealtime() - pendingSince > 10000) {
            pending.close(); pending = null;
        }
        return running || pending != null;
    }

    static void offer(Context context, WifiRelayDiscovery.Link link) {
        synchronized (RelayService.class) {
            if (busy() || !Settings.get(context).getBoolean(Settings.ENABLED, false)) { link.close(); return; }
            pending = link;
            pendingSince = SystemClock.elapsedRealtime();
        }
        try {
            context.startForegroundService(new Intent(context, RelayService.class).setAction(HANDOFF));
        } catch (RuntimeException e) {
            synchronized (RelayService.class) {
                if (pending == link) { pending = null; link.close(); }
            }
            Diagnostics.log(context, "AA link foreground start failed: " + e);
        }
    }

    private static synchronized WifiRelayDiscovery.Link takePending() {
        WifiRelayDiscovery.Link link = pending;
        pending = null;
        return link;
    }

    static void stop(Context context) {
        Settings.get(context).edit().putBoolean(Settings.ENABLED, false).apply();
        PresenceSetup.stop(context);
        WifiRelayDiscovery.Link abandoned = takePending();
        if (abandoned != null) abandoned.close();
        context.stopService(new Intent(context, RelayService.class));
        waitingStatus("Relay off", "Enable automatic relay to connect to the car.", "", "");
    }

    static void endIdleFallback(Context context) {
        if (running && !connected && !managedForeground) context.stopService(new Intent(context, RelayService.class));
    }

    static void waitingStatus(String title, String message, String local, String peer) {
        if (running) return;
        status = title; detail = message; wifiIp = local; headUnitIp = peer;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stop(this); return START_NOT_STICKY; }
        WifiRelayDiscovery.Link link = takePending();
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false)) {
            if (link != null) link.close();
            stopSelf(); return START_NOT_STICKY;
        }
        String reason = intent == null ? "System restart" : intent.getStringExtra(WAKE_REASON);
        if (active) {
            if (link != null) link.close();
            idleDeadline = SystemClock.elapsedRealtime() + IDLE_WINDOW_MS;
            if (reason != null) wakeDiscovery(reason, 90000);
            return companionSession ? START_NOT_STICKY : START_STICKY;
        }
        startForeground(1, notification(link != null ? "Connecting to head unit" : "Waiting for car Wi-Fi"));
        // An expired handoff must not leave an always-on foreground service.
        if (link == null && intent != null && HANDOFF.equals(intent.getAction())) {
            stopSelf(); return START_NOT_STICKY;
        }
        active = true; running = true;
        companionSession = link != null;
        managedForeground = companionSession;
        idleDeadline = SystemClock.elapsedRealtime() + IDLE_WINDOW_MS;
        networks = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        wakeDiscovery(link != null ? "Android Auto tunnel detected" : reason == null ? "Service restart" : reason, 90000);
        if (!companionSession) {
            try {
                NetworkRequest wifi = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build();
                networks.registerNetworkCallback(wifi, wifiCallback);
                wifiCallbackRegistered = true;
            } catch (RuntimeException e) { log("Wi-Fi wake callback unavailable: " + e); }
        }
        com.genymobile.gnirehtet.relay.Log.setDiagnosticSink(message -> log("Packet relay: " + message));
        log("Relay 0.3.3 started; Android API " + android.os.Build.VERSION.SDK_INT
                + (companionSession ? " (companion handoff)" : " (Bluetooth/manual discovery)"));
        new Thread(() -> {
            try {
                if (link != null) handle(link);
                else serve();
            } finally {
                stopSelf();
            }
        }, "yawl-relay").start();
        return companionSession ? START_NOT_STICKY : START_STICKY;
    }

    private synchronized void wakeDiscovery(String reason, long duration) {
        if (!active || connected) return;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power == null) return;
        if (discoveryWake == null) {
            discoveryWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yawl.aa.tunnel:discovery");
            discoveryWake.setReferenceCounted(false);
        }
        // Bluetooth/AA startup may occur with the screen off. This short wake window
        // allows the car's AP and local TCP handshake to come up without user interaction.
        if (!discoveryWake.isHeld()) log("Automatic discovery wake: " + reason);
        discoveryWake.acquire(duration);
    }

    private synchronized void releaseDiscoveryWake() {
        if (discoveryWake != null && discoveryWake.isHeld()) discoveryWake.release();
    }

    private synchronized void requestCellular() {
        if (!active || requestRegistered) return;
        try {
            NetworkRequest request = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            requestRegistered = true;
            networks.requestNetwork(request, callback);
            log("Requested cellular network for this relay session");
        } catch (RuntimeException e) { requestRegistered = false; log("Cellular request failed: " + e); }
    }

    private synchronized void releaseCellular() {
        if (requestRegistered) {
            requestRegistered = false;
            try { networks.unregisterNetworkCallback(callback); } catch (IllegalArgumentException ignored) {}
            log("Released relay cellular network request");
        }
        cellular = null;
    }

    private Notification notification(String text) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Internet link", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, RelayService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(getApplicationInfo().icon).setContentTitle("YAWL AA Tunnel")
                .setContentText(text).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Disable auto-connect", stop).build()).build();
    }

    private boolean keepSearching() {
        if (!active || !Settings.get(this).getBoolean(Settings.ENABLED, false)) return false;
        // A paired car can restart AA without reconnecting Bluetooth. CDM provides
        // a bound idle service on modern phones; otherwise retain a bounded search
        // window or watch while the specifically selected car is still connected.
        boolean carStillConnected = !Settings.get(this).getString(Settings.AUTO_CAR, "").isEmpty()
                && Settings.get(this).getBoolean(Settings.AUTO_CAR_CONNECTED, false);
        return SystemClock.elapsedRealtime() < idleDeadline || (carStillConnected && !PresenceSetup.managed(this));
    }

    private void serve() {
        try (WifiRelayDiscovery search = new WifiRelayDiscovery(this, (title, message, local, peer) -> {
            wifiIp = local; headUnitIp = peer; setStatus(title, message);
        })) {
            discovery = search;
            while (keepSearching()) {
                WifiRelayDiscovery.Link link = search.await(this::keepSearching);
                if (link == null) break;
                boolean established = handle(link);
                if (established) {
                    if (PresenceSetup.managed(this)) break;
                    idleDeadline = SystemClock.elapsedRealtime() + 30000;
                }
            }
        } finally { discovery = null; }
        log("Idle relay search finished; automatic startup remains enabled");
    }

    private boolean handle(WifiRelayDiscovery.Link link) {
        SocketChannel client = link.channel;
        WifiCandidates.Endpoint endpoint = link.endpoint;
        String direction = link.direction;
        tunnel = client;
        wifiIp = endpoint.local.getHostAddress();
        headUnitIp = client.socket().getInetAddress().getHostAddress();
        PowerManager.WakeLock wake = null;
        boolean established = false;
        try {
            Socket socket = client.socket();
            socket.setTcpNoDelay(true); socket.setKeepAlive(true);
            // Discovery has verified the HU's protocol hello. Request cellular only
            // for this relay session, then complete the handshake.
            requestCellular();
            long deadline = android.os.SystemClock.elapsedRealtime() + 3500;
            while (active && cellular == null && android.os.SystemClock.elapsedRealtime() < deadline) pause(100);
            final Network mobile = cellular;
            if (mobile == null) throw new IOException("HU reached, but Android did not provide cellular data");
            Protocol.respondServerHello(socket);
            log("Relay handshake completed (" + direction + "), phone=" + socket.getLocalAddress() + ", HU=" + socket.getInetAddress());
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yawl.aa.tunnel:relay");
            wake.setReferenceCounted(false); wake.acquire();
            connected = true; established = true;
            releaseDiscoveryWake();
            setStatus("Head unit connected", "Relaying cellular internet over Wi-Fi (" + direction + ").");
            RelaySession.run(client, new SocketBinder() {
                @Override public void bind(Socket outbound) throws IOException { mobile.bindSocket(outbound); }
                @Override public void bind(DatagramSocket outbound) throws IOException { mobile.bindSocket(outbound); }
            }, () -> active && mobile.equals(cellular) && WifiCandidates.stillPresent(this, networks, endpoint));
            log("Relay session ended");
        } catch (IOException | RuntimeException e) {
            if (active) { log("Relay session (" + direction + ") failed: " + e); setStatus("Relay disconnected", e.getMessage()); }
        } finally {
            if (wake != null && wake.isHeld()) wake.release();
            connected = false; closeTunnel(); link.close(); releaseCellular();
        }
        return established;
    }

    private void log(String message) { Diagnostics.log(this, message); }
    private void setStatus(String title, String message) {
        if (message == null) message = "Connection ended";
        boolean changed = !status.equals(title) || !detail.equals(message);
        status = title; detail = message;
        if (active && changed) {
            log(title + ": " + message);
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.notify(1, notification(title));
        }
    }
    private void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
    private void closeTunnel() {
        SocketChannel value = tunnel; tunnel = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }
    @Override public void onDestroy() {
        active = false; connected = false; managedForeground = false;
        if (wifiCallbackRegistered) {
            try { networks.unregisterNetworkCallback(wifiCallback); } catch (IllegalArgumentException ignored) {}
            wifiCallbackRegistered = false;
        }
        releaseDiscoveryWake();
        WifiRelayDiscovery search = discovery;
        if (search != null) search.close();
        closeTunnel(); releaseCellular(); wifiIp = ""; headUnitIp = "";
        log("Relay foreground service stopped");
        com.genymobile.gnirehtet.relay.Log.setDiagnosticSink(null);
        stopForeground(true);
        running = false;
        if (Settings.get(this).getBoolean(Settings.ENABLED, false)) {
            waitingStatus("Automatic relay enabled", "Waiting for the next Android Auto connection.", "", "");
        } else {
            waitingStatus("Relay off", "Enable automatic relay to connect to the car.", "", "");
        }
        super.onDestroy();
    }
}
