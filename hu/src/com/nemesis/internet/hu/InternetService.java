package com.nemesis.internet.hu;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import com.nemesis.internet.Protocol;
import com.nemesis.internet.Routes;
import com.nemesis.internet.Settings;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Establish a VPN only while the phone relay and selected projection session are reachable. */
public final class InternetService extends VpnService {
    private static final String TAG = "NemesisInternet";
    static volatile String status = "Internet link off";
    static volatile String detail = "Enable the link when wireless Android Auto is connected.";
    static volatile boolean running;
    static volatile boolean connected;
    static final AtomicLong uploaded = new AtomicLong();
    static final AtomicLong downloaded = new AtomicLong();

    private volatile boolean active;
    private volatile Socket tunnel;
    private volatile ParcelFileDescriptor tun;

    private static final class VpnSetupException extends IOException {
        VpnSetupException(String message, Throwable cause) { super(message, cause); }
    }

    static void start(Context context) { context.startService(new Intent(context, InternetService.class)); }
    static void stop(Context context) {
        Settings.get(context).edit().putBoolean(Settings.ENABLED, false).apply();
        context.stopService(new Intent(context, InternetService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false) || VpnService.prepare(this) != null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active) return START_STICKY;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        Notification notification = new Notification.Builder(this)
                .setSmallIcon(getApplicationInfo().icon).setContentTitle("Nemesis Internet")
                .setContentText("Connecting head unit to your phone").setContentIntent(open).setOngoing(true).build();
        startForeground(1, notification);
        active = true;
        running = true;
        uploaded.set(0);
        downloaded.set(0);
        new Thread(new Runnable() { @Override public void run() { connectLoop(); } }, "nemesis-link").start();
        return START_STICKY;
    }

    private void connectLoop() {
        String manual = Settings.get(this).getString(Settings.HOST, "");
        boolean requireAa = Settings.get(this).getBoolean(Settings.REQUIRE_AA, true);
        int[] ports;
        try { ports = Peers.parsePorts(Settings.get(this).getString(Settings.PORTS, Peers.DEFAULT_PORTS)); }
        catch (IllegalArgumentException e) { ports = Peers.parsePorts(Peers.DEFAULT_PORTS); }
        while (active) {
            List<String> peers = Peers.candidates(manual, requireAa, ports);
            setStatus(peers.isEmpty() && requireAa ? "Waiting for Android Auto" : "Waiting for phone", peers.isEmpty()
                    ? "Connect wireless Android Auto and start the phone relay. For a nonstandard projection port, adjust Link settings."
                    : "Looking for the phone relay on the Wi-Fi link.");
            if (requireAa && peers.isEmpty()) {
                // The NEMESIS supervisor will start us again when projection has an active peer.
                stopSelf();
                return;
            }
            for (String peer : peers) {
                if (!active) break;
                try {
                    connect(peer, requireAa, ports);
                } catch (VpnSetupException e) {
                    if (active) {
                        Log.w(TAG, "HU VPN setup failed", e);
                        setStatus("HU VPN unavailable", "Phone link reached. Android could not establish the virtual interface. Retrying shortly.");
                        closeTunnel();
                        closeTun();
                        for (int i = 0; active && i < 20; i++) pause(1000);
                    }
                } catch (IOException | RuntimeException e) {
                    if (active) {
                        Log.i(TAG, "Connection to " + peer + " ended: " + e.getMessage());
                        setStatus("Waiting for phone", "Check the phone relay and Wi-Fi address. Retrying.");
                    }
                } finally {
                    connected = false;
                    closeTunnel();
                    closeTun();
                }
            }
            if (active) pause(2500);
        }
    }

    private void connect(String peer, boolean requireAa, int[] ports) throws IOException {
        Socket socket = new Socket();
        tunnel = socket;
        InetAddress local = Peers.sourceFor(peer);
        // KitKat needs the socket's actual file descriptor before protect() can mark it.
        socket.bind(new InetSocketAddress(local, 0));
        if (!protect(socket)) Log.i(TAG, "Socket protection unavailable; the peer is explicitly excluded from VPN routes");
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        socket.connect(new InetSocketAddress(Routes.address(peer), Protocol.PORT), 2500);
        Protocol.connectClient(socket);
        DataInputStream fromPhone = new DataInputStream(socket.getInputStream());
        fromPhone.readInt(); // Gnirehtet's session identifier precedes IPv4 packet data.
        if (!active) return;
        ParcelFileDescriptor descriptor = establish(peer);
        tun = descriptor;
        if (!active) return;
        connected = true;
        setStatus("Phone link active", "Internet traffic is tunneled to " + peer + ". Local vehicle and projection routes stay direct.");
        forward(descriptor, socket, fromPhone, peer, requireAa, ports);
    }

    private ParcelFileDescriptor establish(String peer) throws IOException {
        Builder builder = new Builder().setSession("Nemesis Internet").setMtu(Protocol.MTU)
                .addAddress("198.18.0.1", 32).addDnsServer("1.1.1.1").addDnsServer("8.8.8.8");
        for (Routes.Prefix route : Routes.internetRoutes(Peers.connectedPrefixes(peer))) {
            builder.addRoute(route.ip(), route.length);
        }
        // The Android 4.4 descriptor is nonblocking; the forwarding loop handles EAGAIN.
        try {
            ParcelFileDescriptor descriptor = builder.establish();
            if (descriptor == null) throw new VpnSetupException("Android declined the VPN interface", null);
            return descriptor;
        } catch (RuntimeException e) {
            throw new VpnSetupException("Android VPN interface could not be configured", e);
        }
    }

    private void forward(ParcelFileDescriptor descriptor, final Socket socket, DataInputStream fromPhone,
                         final String peer, final boolean requireAa, final int[] ports) throws IOException {
        final AtomicBoolean session = new AtomicBoolean(true);
        final FileInputStream fromTun = new FileInputStream(descriptor.getFileDescriptor());
        FileOutputStream toTun = new FileOutputStream(descriptor.getFileDescriptor());
        final OutputStream toPhone = socket.getOutputStream();
        Thread uplink = new Thread(new Runnable() {
            @Override public void run() {
                byte[] packet = new byte[65535];
                long heartbeat = android.os.SystemClock.elapsedRealtime();
                long lastProjectionCheck = heartbeat;
                int missing = 0;
                try {
                    while (active && session.get()) {
                        int count;
                        try { count = fromTun.read(packet); }
                        catch (IOException e) { if (!wouldBlock(e)) throw e; count = 0; }
                        if (count < 0) throw new IOException("VPN interface closed");
                        if (count >= 20 && (packet[0] & 240) == 64 && ((packet[9] & 255) == 6 || (packet[9] & 255) == 17)) {
                            if (Protocol.packetLength(packet) == count) {
                                toPhone.write(packet, 0, count);
                                uploaded.addAndGet(count);
                            }
                        }
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (requireAa && now - lastProjectionCheck >= 2000) {
                            lastProjectionCheck = now;
                            if (Peers.projectionPeers(ports, peer).isEmpty()) missing++;
                            else missing = 0;
                            if (missing >= 2) throw new IOException("Android Auto session ended");
                        }
                        if (now - heartbeat >= Protocol.HEARTBEAT_MS) {
                            toPhone.write(Protocol.heartbeat());
                            heartbeat = now;
                        }
                        if (count == 0) pause(8);
                    }
                } catch (IOException e) {
                    if (active && session.get()) Log.i(TAG, "VPN uplink closed: " + e.getMessage());
                } finally {
                    session.set(false);
                    try { socket.close(); } catch (IOException ignored) {}
                }
            }
        }, "nemesis-uplink");
        uplink.start();
        try {
            byte[] packet = new byte[65535];
            while (active && session.get()) {
                fromPhone.readFully(packet, 0, 20);
                int length = Protocol.packetLength(packet);
                fromPhone.readFully(packet, 20, length - 20);
                if (Protocol.isHeartbeat(packet, length)) continue;
                if ((packet[9] & 255) != 6 && (packet[9] & 255) != 17) continue;
                while (active && session.get()) {
                    try {
                        toTun.write(packet, 0, length);
                        downloaded.addAndGet(length);
                        break;
                    } catch (IOException e) {
                        if (!wouldBlock(e)) throw e;
                        pause(8);
                    }
                }
            }
        } finally {
            session.set(false);
            try { socket.close(); } catch (IOException ignored) {}
            // Closing the TUN descriptor removes routes and releases the nonblocking reader.
            closeTun();
            try { uplink.join(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }

    private static boolean wouldBlock(IOException e) {
        String message = e.getMessage();
        return message != null && (message.contains("EAGAIN") || message.contains("EWOULDBLOCK")
                || message.contains("temporarily unavailable"));
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    private void setStatus(String title, String message) { status = title; detail = message; }
    private void closeTunnel() {
        Socket value = tunnel;
        tunnel = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }
    private void closeTun() {
        ParcelFileDescriptor value = tun;
        tun = null;
        if (value != null) try { value.close(); } catch (IOException ignored) {}
    }

    @Override public void onRevoke() { stop(this); super.onRevoke(); }

    @Override public void onDestroy() {
        active = false;
        running = false;
        connected = false;
        closeTunnel();
        closeTun();
        if (Settings.get(this).getBoolean(Settings.ENABLED, false)) {
            setStatus("Waiting for Android Auto", "The enabled link will start when wireless projection connects.");
        } else {
            setStatus("Internet link off", "Enable the link when wireless Android Auto is connected.");
        }
        stopForeground(true);
        super.onDestroy();
    }
}
