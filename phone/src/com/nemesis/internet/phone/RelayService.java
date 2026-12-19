package com.nemesis.internet.phone;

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
import com.genymobile.gnirehtet.relay.RelaySession;
import com.genymobile.gnirehtet.relay.SocketBinder;
import com.nemesis.internet.Protocol;
import com.nemesis.internet.Settings;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;

/** Cellular relay. A phone can initiate the Wi-Fi socket or accept it from the HU. */
public final class RelayService extends Service {
    private static final String CHANNEL = "nemesis_internet";
    private static final String STOP = "com.nemesis.internet.phone.STOP";
    private static final String WAKE_REASON = "wake_reason";
    static volatile String status = "Relay off";
    static volatile String detail = "Start sharing to inspect the Wi-Fi connection.";
    static volatile String wifiIp = "";
    static volatile String headUnitIp = "";
    static volatile boolean running;
    static volatile boolean connected;

    private volatile boolean active;
    private volatile Network cellular;
    private volatile ServerSocketChannel listener;
    private volatile SocketChannel tunnel;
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
        context.startForegroundService(new Intent(context, RelayService.class).putExtra(WAKE_REASON, reason));
    }
    static void stop(Context context) {
        Settings.get(context).edit().putBoolean(Settings.ENABLED, false).apply();
        context.stopService(new Intent(context, RelayService.class));
    }
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stop(this); return START_NOT_STICKY; }
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false)) { stopSelf(); return START_NOT_STICKY; }
        String reason = intent == null ? "System restart" : intent.getStringExtra(WAKE_REASON);
        if (active) {
            if (reason != null) wakeDiscovery(reason, 90000);
            return START_STICKY;
        }
        startForeground(1, notification("Waiting for car Wi-Fi"));
        active = true; running = true;
        networks = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        wakeDiscovery(reason == null ? "Service restart" : reason, 90000);
        try {
            NetworkRequest wifi = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build();
            networks.registerNetworkCallback(wifi, wifiCallback);
            wifiCallbackRegistered = true;
        } catch (RuntimeException e) { log("Wi-Fi wake callback unavailable: " + e); }
        com.genymobile.gnirehtet.relay.Log.setDiagnosticSink(message -> log("Packet relay: " + message));
        log("Relay 0.2.1 started; Android API " + android.os.Build.VERSION.SDK_INT);
        new Thread(this::serve, "nemesis-relay").start();
        return START_STICKY;
    }

    private synchronized void wakeDiscovery(String reason, long duration) {
        if (!active || connected) return;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power == null) return;
        if (discoveryWake == null) {
            discoveryWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nemesis.internet:discovery");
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
        return new Notification.Builder(this, CHANNEL).setSmallIcon(getApplicationInfo().icon).setContentTitle("Nemesis Internet")
                .setContentText(text).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build()).build();
    }

    private void serve() {
        String previous = "";
        long lastReport = 0;
        while (active) {
            try {
                List<WifiCandidates.Endpoint> endpoints = WifiCandidates.find(this, networks);
                StringBuilder summary = new StringBuilder();
                for (WifiCandidates.Endpoint endpoint : endpoints) {
                    if (summary.length() > 0) summary.append("; ");
                    summary.append(endpoint.description());
                }
                String current = summary.length() == 0 ? "no usable Wi-Fi IPv4 address/gateway" : summary.toString();
                long now = android.os.SystemClock.elapsedRealtime();
                if (!current.equals(previous) || now - lastReport >= 30000) {
                    log("Discovery: " + current);
                    log(WifiCandidates.inventory(this, networks));
                    previous = current; lastReport = now;
                }
                if (endpoints.isEmpty()) {
                    wifiIp = ""; headUnitIp = "";
                    setStatus("Waiting for car Wi-Fi", "Android has not exposed a usable Wi-Fi address or access point. View logs for details.");
                    pause(1500); continue;
                }
                for (WifiCandidates.Endpoint endpoint : endpoints) {
                    if (!active || !WifiCandidates.stillPresent(this, networks, endpoint)) continue;
                    wifiIp = endpoint.local.getHostAddress();
                    headUnitIp = endpoint.peers.get(0).getHostAddress();
                    for (InetAddress peer : endpoint.peers) {
                        if (!active) break;
                        headUnitIp = peer.getHostAddress();
                        setStatus("Connecting to head unit", "Trying " + wifiIp + " → " + headUnitIp + ":" + Protocol.PORT);
                        SocketChannel client = connect(endpoint, peer);
                        if (client != null && handle(client, endpoint, "phone initiated")) break;
                    }
                    if (!active) break;
                    if (WifiCandidates.stillPresent(this, networks, endpoint)) listen(endpoint);
                }
            } catch (RuntimeException e) {
                log("Discovery/relay error: " + e);
                setStatus("Relay error", e.toString());
            } finally { closeListener(); closeTunnel(); releaseCellular(); connected = false; }
            if (active) pause(1000);
        }
    }

    private SocketChannel connect(WifiCandidates.Endpoint endpoint, InetAddress peer) {
        // A local-only network can be denied to ordinary applications. Try an explicit
        // Network binding first, then a local-interface source bind when that fails.
        int attempts = endpoint.network == null ? 1 : 2;
        for (int attempt = 0; attempt < attempts && active; attempt++) {
            SocketChannel client = null;
            String mode = endpoint.network != null && attempt == 0 ? "Wi-Fi Network binding" : "local address binding";
            try {
                client = SocketChannel.open(); tunnel = client;
                client.configureBlocking(true);
                Socket socket = client.socket();
                if (endpoint.network != null && attempt == 0) endpoint.network.bindSocket(socket);
                socket.bind(new InetSocketAddress(endpoint.local, 0));
                socket.connect(new InetSocketAddress(peer, Protocol.PORT), 1700);
                log("Connected to HU " + peer.getHostAddress() + " using " + mode + ", local=" + socket.getLocalAddress());
                return client;
            } catch (IOException | RuntimeException e) {
                log("Connect " + endpoint.local.getHostAddress() + " -> " + peer.getHostAddress() + " (" + mode + "): " + e);
                if (client != null) try { client.close(); } catch (IOException ignored) {}
                tunnel = null;
                if (attempt + 1 == attempts) setStatus("Waiting for HU", peer.getHostAddress() + ": " + e.getMessage());
            }
        }
        return null;
    }

    private void listen(WifiCandidates.Endpoint endpoint) {
        try {
            ServerSocketChannel server = ServerSocketChannel.open(); listener = server;
            server.socket().setReuseAddress(true);
            server.socket().bind(new InetSocketAddress(endpoint.local, Protocol.PORT));
            server.configureBlocking(false);
            log("Listening for HU on " + endpoint.local.getHostAddress() + ":" + Protocol.PORT + " allowed=" + endpoint.peers);
            setStatus("Waiting for head unit", "Listening on " + endpoint.local.getHostAddress() + ":" + Protocol.PORT);
            long deadline = android.os.SystemClock.elapsedRealtime() + 7500;
            while (active && WifiCandidates.stillPresent(this, networks, endpoint)
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                SocketChannel client = server.accept();
                if (client == null) { pause(200); continue; }
                tunnel = client; client.configureBlocking(true);
                InetAddress remote = client.socket().getInetAddress();
                boolean allowed = false;
                for (InetAddress peer : endpoint.peers) if (sameIpv4(peer, remote)) allowed = true;
                if (!allowed) {
                    log("Rejected incoming peer " + remote.getHostAddress() + "; expected AP " + endpoint.peers);
                    setStatus("Unexpected HU address", "Incoming peer " + remote.getHostAddress() + " differs from the detected AP. See logs.");
                    closeTunnel(); continue;
                }
                headUnitIp = remote.getHostAddress();
                log("Accepted HU connection from " + headUnitIp);
                if (handle(client, endpoint, "HU initiated")) break;
            }
        } catch (IOException | RuntimeException e) { log("Listen on " + endpoint.local.getHostAddress() + " failed: " + e); }
        finally { closeListener(); closeTunnel(); }
    }

    private boolean handle(SocketChannel client, WifiCandidates.Endpoint endpoint, String direction) {
        PowerManager.WakeLock wake = null;
        boolean established = false;
        try {
            Socket socket = client.socket();
            socket.setTcpNoDelay(true); socket.setKeepAlive(true);
            // A cellular request is needed only after a real HU TCP connection has arrived.
            requestCellular();
            long deadline = android.os.SystemClock.elapsedRealtime() + 3500;
            while (active && cellular == null && android.os.SystemClock.elapsedRealtime() < deadline) pause(100);
            final Network mobile = cellular;
            if (mobile == null) throw new IOException("HU reached, but Android did not provide cellular data");
            Protocol.acceptServer(socket);
            log("Relay handshake completed (" + direction + "), phone=" + socket.getLocalAddress() + ", HU=" + socket.getInetAddress());
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nemesis.internet:relay");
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
            connected = false; closeTunnel(); releaseCellular();
        }
        return established;
    }

    private static boolean sameIpv4(InetAddress expected, InetAddress actual) {
        if (expected.equals(actual)) return true;
        byte[] a = actual.getAddress(), e = expected.getAddress();
        if (a.length != 16 || e.length != 4 || a[10] != (byte)255 || a[11] != (byte)255) return false;
        for (int i = 0; i < 10; i++) if (a[i] != 0) return false;
        for (int i = 0; i < 4; i++) if (a[12+i] != e[i]) return false;
        return true;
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
    private void closeListener() {
        ServerSocketChannel value = listener; listener = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }
    private void closeTunnel() {
        SocketChannel value = tunnel; tunnel = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }
    @Override public void onDestroy() {
        active = false; running = false; connected = false;
        if (wifiCallbackRegistered) {
            try { networks.unregisterNetworkCallback(wifiCallback); } catch (IllegalArgumentException ignored) {}
            wifiCallbackRegistered = false;
        }
        releaseDiscoveryWake();
        closeListener(); closeTunnel(); releaseCellular(); wifiIp = ""; headUnitIp = "";
        log("Relay stopped"); setStatus("Relay off", "Start sharing to inspect the Wi-Fi connection.");
        com.genymobile.gnirehtet.relay.Log.setDiagnosticSink(null);
        stopForeground(true); super.onDestroy();
    }
}
