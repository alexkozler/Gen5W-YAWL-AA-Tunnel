package com.yawl.aatunnel.phone;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.SystemClock;
import com.yawl.aatunnel.Protocol;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Local Wi-Fi discovery. The caller takes ownership of a connected socket. */
final class WifiRelayDiscovery implements AutoCloseable {
    interface Status {
        void update(String title, String detail, String wifiIp, String headUnitIp);
    }

    static final class Link implements AutoCloseable {
        final SocketChannel channel;
        final WifiCandidates.Endpoint endpoint;
        final String direction;

        Link(SocketChannel channel, WifiCandidates.Endpoint endpoint, String direction) {
            this.channel = channel;
            this.endpoint = endpoint;
            this.direction = direction;
        }

        @Override public void close() {
            try { channel.close(); } catch (IOException ignored) {}
        }
    }

    private final Context context;
    private final ConnectivityManager networks;
    private final Status status;
    private volatile boolean closed;
    private SocketChannel candidate;
    private ServerSocketChannel listener;
    private String previous = "";
    private long lastReport;

    WifiRelayDiscovery(Context context, Status status) {
        this.context = context.getApplicationContext();
        networks = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.status = status;
    }

    private boolean active(BooleanSupplier keepRunning) { return !closed && keepRunning.getAsBoolean(); }

    Link await(BooleanSupplier keepRunning) {
        while (active(keepRunning)) {
            try {
                List<WifiCandidates.Endpoint> endpoints = WifiCandidates.find(context, networks);
                reportInventory(endpoints);
                if (endpoints.isEmpty()) {
                    status.update("Waiting for car Wi-Fi", "Automatic relay enabled. Waiting for the projection Wi-Fi link.", "", "");
                    pause(1500);
                    continue;
                }
                for (WifiCandidates.Endpoint endpoint : endpoints) {
                    if (!active(keepRunning)) return null;
                    if (!WifiCandidates.stillPresent(context, networks, endpoint)) continue;
                    for (InetAddress peer : endpoint.peers) {
                        if (!active(keepRunning)) return null;
                        status.update("Waiting for Android Auto", "Looking for the head unit's enabled tunnel.",
                                endpoint.local.getHostAddress(), peer.getHostAddress());
                        Link link = connect(endpoint, peer, keepRunning);
                        if (link != null) return link;
                    }
                    if (active(keepRunning) && WifiCandidates.stillPresent(context, networks, endpoint)) {
                        Link link = listen(endpoint, keepRunning);
                        if (link != null) return link;
                    }
                }
            } catch (RuntimeException e) {
                log("Discovery error: " + e);
            } finally {
                closeListener();
                closeCandidate();
            }
            pause(1000);
        }
        return null;
    }

    private void reportInventory(List<WifiCandidates.Endpoint> endpoints) {
        StringBuilder summary = new StringBuilder();
        for (WifiCandidates.Endpoint endpoint : endpoints) {
            if (summary.length() > 0) summary.append("; ");
            summary.append(endpoint.description());
        }
        String current = summary.length() == 0 ? "no usable Wi-Fi IPv4 address/gateway" : summary.toString();
        long now = SystemClock.elapsedRealtime();
        if (!current.equals(previous) || now - lastReport >= 30000) {
            log("Discovery: " + current);
            log(WifiCandidates.inventory(context, networks));
            previous = current;
            lastReport = now;
        }
    }

    private Link connect(WifiCandidates.Endpoint endpoint, InetAddress peer, BooleanSupplier keepRunning) {
        int attempts = endpoint.network == null ? 1 : 2;
        for (int attempt = 0; attempt < attempts && active(keepRunning); attempt++) {
            String mode = endpoint.network != null && attempt == 0 ? "Wi-Fi Network binding" : "local address binding";
            try {
                SocketChannel client = SocketChannel.open();
                if (!ownCandidate(client, keepRunning)) return null;
                client.configureBlocking(true);
                Socket socket = client.socket();
                if (endpoint.network != null && attempt == 0) endpoint.network.bindSocket(socket);
                socket.bind(new InetSocketAddress(endpoint.local, 0));
                socket.connect(new InetSocketAddress(peer, Protocol.PORT), 1700);
                Protocol.receiveClientHello(socket);
                log("Verified HU hello from " + peer.getHostAddress() + " using " + mode);
                return transfer(client, endpoint, "phone initiated", keepRunning);
            } catch (IOException | RuntimeException e) {
                if (active(keepRunning)) log("Connect " + endpoint.local.getHostAddress() + " -> " + peer.getHostAddress() + " (" + mode + "): " + e);
                closeCandidate();
            }
        }
        return null;
    }

    private Link listen(WifiCandidates.Endpoint endpoint, BooleanSupplier keepRunning) {
        try {
            ServerSocketChannel server = ServerSocketChannel.open();
            synchronized (this) {
                if (!active(keepRunning)) { server.close(); return null; }
                listener = server;
            }
            server.socket().setReuseAddress(true);
            server.socket().bind(new InetSocketAddress(endpoint.local, Protocol.PORT));
            server.configureBlocking(false);
            log("Listening for HU on " + endpoint.local.getHostAddress() + ":" + Protocol.PORT);
            status.update("Waiting for Android Auto", "Listening for the head unit's enabled tunnel.",
                    endpoint.local.getHostAddress(), endpoint.peers.get(0).getHostAddress());
            long deadline = SystemClock.elapsedRealtime() + 7500;
            while (active(keepRunning) && WifiCandidates.stillPresent(context, networks, endpoint)
                    && SystemClock.elapsedRealtime() < deadline) {
                SocketChannel client = server.accept();
                if (client == null) { pause(200); continue; }
                if (!ownCandidate(client, keepRunning)) return null;
                client.configureBlocking(true);
                InetAddress remote = client.socket().getInetAddress();
                boolean allowed = false;
                for (InetAddress peer : endpoint.peers) if (sameIpv4(peer, remote)) allowed = true;
                if (!allowed) {
                    log("Rejected incoming peer " + remote.getHostAddress() + "; expected AP " + endpoint.peers);
                    closeCandidate();
                    continue;
                }
                Protocol.receiveClientHello(client.socket());
                log("Verified HU hello from " + remote.getHostAddress());
                return transfer(client, endpoint, "HU initiated", keepRunning);
            }
        } catch (IOException | RuntimeException e) {
            if (active(keepRunning)) log("Listen on " + endpoint.local.getHostAddress() + " failed: " + e);
        } finally {
            closeListener();
            closeCandidate();
        }
        return null;
    }

    private synchronized boolean ownCandidate(SocketChannel client, BooleanSupplier keepRunning) throws IOException {
        if (!active(keepRunning)) { client.close(); return false; }
        candidate = client;
        return true;
    }

    private synchronized Link transfer(SocketChannel client, WifiCandidates.Endpoint endpoint,
                                       String direction, BooleanSupplier keepRunning) {
        if (candidate != client || !active(keepRunning)) return null;
        candidate = null;
        return new Link(client, endpoint, direction);
    }

    private static boolean sameIpv4(InetAddress expected, InetAddress actual) {
        if (expected.equals(actual)) return true;
        byte[] a = actual.getAddress(), e = expected.getAddress();
        if (a.length != 16 || e.length != 4 || a[10] != (byte)255 || a[11] != (byte)255) return false;
        for (int i = 0; i < 10; i++) if (a[i] != 0) return false;
        for (int i = 0; i < 4; i++) if (a[12+i] != e[i]) return false;
        return true;
    }

    private void log(String message) { Diagnostics.log(context, message); }
    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    private synchronized void closeCandidate() {
        if (candidate != null) try { candidate.close(); } catch (IOException ignored) {}
        candidate = null;
    }
    private synchronized void closeListener() {
        if (listener != null) try { listener.close(); } catch (IOException ignored) {}
        listener = null;
    }
    @Override public synchronized void close() {
        closed = true;
        closeListener();
        closeCandidate();
    }
}
