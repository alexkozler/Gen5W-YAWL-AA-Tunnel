package com.nemesis.internet.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.genymobile.gnirehtet.relay.RelaySession;
import com.genymobile.gnirehtet.relay.SocketBinder;
import com.nemesis.internet.Protocol;
import com.nemesis.internet.Routes;
import com.nemesis.internet.Settings;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

public final class RelayService extends Service {
    private static final String CHANNEL = "nemesis_internet";
    private static final String STOP = "com.nemesis.internet.phone.STOP";
    private static final String TAG = "NemesisRelay";
    static volatile String status = "Relay off";
    static volatile String detail = "Start sharing to see your Wi-Fi address.";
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

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { if (active && requestRegistered) cellular = network; }
        @Override public void onLost(Network network) {
            if (network.equals(cellular)) cellular = null;
        }
    };

    static void start(Context context) {
        context.startForegroundService(new Intent(context, RelayService.class));
    }

    static void stop(Context context) {
        Settings.get(context).edit().putBoolean(Settings.ENABLED, false).apply();
        context.stopService(new Intent(context, RelayService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stop(this);
            return START_NOT_STICKY;
        }
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active) return START_STICKY;
        startForeground(1, notification("Waiting for car Wi-Fi"));
        active = true;
        running = true;
        networks = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        new Thread(this::serve, "nemesis-relay").start();
        return START_STICKY;
    }

    private synchronized void requestCellular() {
        if (!active || requestRegistered) return;
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            requestRegistered = true;
            networks.requestNetwork(request, callback);
        } catch (RuntimeException e) {
            requestRegistered = false;
            Log.w(TAG, "Cellular request failed", e);
        }
    }

    private synchronized void releaseCellular() {
        if (requestRegistered) {
            requestRegistered = false;
            try { networks.unregisterNetworkCallback(callback); } catch (IllegalArgumentException ignored) {}
        }
        cellular = null;
    }

    private Notification notification(String text) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Internet link", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, RelayService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(getApplicationInfo().icon).setContentTitle("Nemesis Internet")
                .setContentText(text).setOngoing(true)
                .setContentIntent(open).addAction(new Notification.Action.Builder(null, "Stop", stop).build()).build();
    }

    private static final class WifiEndpoint {
        final Network network;
        final Inet4Address address;
        final int prefix;
        final InetAddress peer;
        WifiEndpoint(Network network, Inet4Address address, int prefix, InetAddress peer) {
            this.network = network; this.address = address; this.prefix = prefix; this.peer = peer;
        }
    }

    private WifiEndpoint wifiEndpoint() {
        String override = Settings.get(this).getString(Settings.PEER, "");
        WifiEndpoint fallback = null;
        for (Network network : networks.getAllNetworks()) {
            NetworkCapabilities caps = networks.getNetworkCapabilities(network);
            LinkProperties properties = networks.getLinkProperties(network);
            if (caps == null || properties == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            if (override.isEmpty() && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                InetAddress address = link.getAddress();
                if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) continue;
                InetAddress peer = accessPoint(properties, (Inet4Address) address, link.getPrefixLength(), override);
                if (peer == null) continue;
                WifiEndpoint endpoint = new WifiEndpoint(network, (Inet4Address) address, link.getPrefixLength(), peer);
                // Gen5W's documented hotspot subnet is preferred if multiple Wi-Fi links exist.
                if (address.getHostAddress().startsWith("192.168.0.")) return endpoint;
                if (fallback == null) fallback = endpoint;
            }
        }
        return fallback;
    }

    private InetAddress accessPoint(LinkProperties properties, Inet4Address local, int prefix, String override) {
        try {
            if (prefix <= 0 || prefix > 32) return null;
            Routes.Prefix subnet = new Routes.Prefix(local.getHostAddress(), prefix);
            if (!override.isEmpty()) {
                InetAddress explicit = Routes.address(override);
                return (prefix == 32 || subnet.contains(Routes.parse(override))) && !local.equals(explicit) ? explicit : null;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                InetAddress dhcp = properties.getDhcpServerAddress();
                if (dhcp instanceof Inet4Address && !local.equals(dhcp) && subnet.contains(Routes.parse(dhcp.getHostAddress()))) return dhcp;
            }
            for (RouteInfo route : properties.getRoutes()) {
                InetAddress gateway = route.getGateway();
                if (route.isDefaultRoute() && gateway instanceof Inet4Address && !local.equals(gateway)
                        && subnet.contains(Routes.parse(gateway.getHostAddress())) && !gateway.isAnyLocalAddress()) return gateway;
            }
            if (prefix < 31) {
                InetAddress first = Routes.address(Routes.format(subnet.start + 1));
                if (!local.equals(first)) return first;
            }
        } catch (IOException | IllegalArgumentException ignored) {}
        return null;
    }

    private boolean stillOnWifi(WifiEndpoint endpoint) {
        LinkProperties properties = networks.getLinkProperties(endpoint.network);
        if (properties == null) return false;
        for (LinkAddress address : properties.getLinkAddresses()) {
            if (endpoint.address.equals(address.getAddress())) return true;
        }
        return false;
    }

    private static boolean sameIpv4(InetAddress expected, InetAddress actual) {
        if (expected.equals(actual)) return true;
        byte[] a = actual.getAddress(), e = expected.getAddress();
        if (a.length != 16 || e.length != 4 || a[10] != (byte) 255 || a[11] != (byte) 255) return false;
        for (int i = 0; i < 10; i++) if (a[i] != 0) return false;
        for (int i = 0; i < 4; i++) if (a[12 + i] != e[i]) return false;
        return true;
    }

    private void serve() {
        while (active) {
            WifiEndpoint wifi = wifiEndpoint();
            wifiIp = wifi == null ? "" : wifi.address.getHostAddress();
            headUnitIp = wifi == null ? "" : wifi.peer.getHostAddress();
            if (wifi == null) {
                releaseCellular();
                setStatus("Waiting for car Wi-Fi", "Connect wireless Android Auto. The projection link must be visible to this app.");
                pause(1500);
                continue;
            }
            requestCellular();
            Network mobile = cellular;
            if (mobile == null) {
                setStatus("Waiting for mobile data", "Wi-Fi is connected. Enable cellular data on the phone.");
                pause(1500);
                continue;
            }
            try {
                serveWifi(wifi, mobile);
            } catch (IOException | RuntimeException e) {
                if (active) {
                    setStatus("Reconnecting", "Wi-Fi or cellular link unavailable. Retrying automatically.");
                    Log.w(TAG, "Relay link closed", e);
                }
            } finally {
                closeListener();
                closeTunnel();
                connected = false;
            }
            if (active) pause(1000);
        }
    }

    private void serveWifi(WifiEndpoint wifi, Network mobile) throws IOException {
        ServerSocketChannel server = ServerSocketChannel.open();
        listener = server;
        server.socket().setReuseAddress(true);
        server.socket().bind(new InetSocketAddress(wifi.address, Protocol.PORT));
        server.configureBlocking(false);
        setStatus("Ready to connect", "Waiting for the head unit at " + wifi.peer.getHostAddress() + ".");
        while (active && mobile.equals(cellular) && stillOnWifi(wifi)) {
            SocketChannel client = server.accept();
            if (client == null) { pause(250); continue; }
            tunnel = client;
            PowerManager.WakeLock wake = null;
            try {
                client.configureBlocking(true);
                Socket socket = client.socket();
                if (!sameIpv4(wifi.peer, socket.getInetAddress())) {
                    throw new IOException("Peer " + socket.getInetAddress().getHostAddress() + " differs from selected HU " + wifi.peer.getHostAddress());
                }
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                Protocol.acceptServer(socket);
                PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
                wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nemesis.internet:relay");
                wake.setReferenceCounted(false);
                wake.acquire();
                connected = true;
                setStatus("Head unit connected", "Relaying internet traffic through mobile data.");
                // The tunnel stays on Wi-Fi. Every forwarded TCP/UDP socket is explicitly cellular.
                RelaySession.run(client, new SocketBinder() {
                    @Override public void bind(Socket outbound) throws IOException { mobile.bindSocket(outbound); }
                    @Override public void bind(DatagramSocket outbound) throws IOException { mobile.bindSocket(outbound); }
                }, () -> active && mobile.equals(cellular) && stillOnWifi(wifi));
            } catch (IOException | RuntimeException e) {
                if (active) Log.w(TAG, "Client connection ended", e);
            } finally {
                if (wake != null && wake.isHeld()) wake.release();
                connected = false;
                closeTunnel();
            }
            if (active) setStatus("Ready to connect", "Waiting for the head unit at " + wifi.peer.getHostAddress() + ".");
        }
    }

    private void setStatus(String title, String message) {
        boolean changed = !status.equals(title);
        status = title;
        detail = message;
        if (active && changed) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.notify(1, notification(title));
        }
    }
    private void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    private void closeListener() {
        ServerSocketChannel value = listener;
        listener = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }
    private void closeTunnel() {
        SocketChannel value = tunnel;
        tunnel = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }

    @Override public void onDestroy() {
        active = false;
        running = false;
        connected = false;
        closeListener();
        closeTunnel();
        releaseCellular();
        wifiIp = "";
        headUnitIp = "";
        setStatus("Relay off", "Start sharing to see your Wi-Fi address.");
        stopForeground(true);
        super.onDestroy();
    }
}
