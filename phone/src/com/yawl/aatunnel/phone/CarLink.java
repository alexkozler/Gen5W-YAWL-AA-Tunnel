package com.yawl.aatunnel.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import com.genymobile.gnirehtet.relay.Log;
import com.genymobile.gnirehtet.relay.RelaySession;
import com.genymobile.gnirehtet.relay.SocketBinder;
import com.yawl.aatunnel.Protocol;
import java.io.EOFException;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the car on the Wi-Fi and carries its internet traffic. One thread, asleep until something happens: a Wi-Fi
 * network or address, a change of Android Auto's connection, the car's call, mobile data, or a wish from the app.
 *
 * Either side may call. We listen on every Wi-Fi address and call the car once for each such event; the car calls when
 * its Android Auto starts. It says hello first, and only while its tunnel is wanted: the first hello is the link.
 */
final class CarLink implements Runnable {
    /** Android Auto sends it when a car connects or leaves (androidx.car.app.connection.CarConnection). */
    private static final String AA_CONNECTION = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED";
    /** How long mobile data may take to come up. The car waits 5 s for our answer. */
    private static final int MOBILE_MS = 3500;
    /** Callers waiting to say hello, at most. */
    private static final int MAX_WAITING = 8;

    private static final Set<Object> HOLDERS = new HashSet<>();
    private static CarLink running;

    private final Context context;
    private final ConnectivityManager networks;
    private final PowerManager.WakeLock searchWake, linkWake;
    private final Selector selector;
    private String inventory = "";

    // What happened since the thread last looked. Set by callbacks, which then wake the selector.
    private volatile boolean wifiChanged = true, callWanted = true;
    private volatile boolean ended;         // switched off, so the link goes too
    private volatile RelaySession session;
    private Network mobile;                 // guarded by this
    private boolean mobileWanted;           // guarded by this

    private CarLink(Context context) throws IOException {
        this.context = context;
        networks = context.getSystemService(ConnectivityManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        searchWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yawl.aa.tunnel:search");
        searchWake.setReferenceCounted(false);
        linkWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yawl.aa.tunnel:link");
        linkWake.setReferenceCounted(false);
        selector = Selector.open();
    }

    /** The search runs for as long as someone holds it; a link that is up is carried to its end. */
    static synchronized void hold(Context context, Object holder) {
        HOLDERS.add(holder);
        if (running != null) { running.ended = false; return; }
        try {
            running = new CarLink(context.getApplicationContext());
            new Thread(running, "yawl-link").start();
        } catch (IOException e) {
            Diagnostics.log(context, "Cannot start the link: " + e);
        }
    }

    static synchronized void release(Object holder) {
        if (HOLDERS.remove(holder) && HOLDERS.isEmpty() && running != null) running.selector.wakeup();
    }

    /** Calls the car now. */
    static synchronized void call(Context context, String why) {
        if (running == null || LinkState.now().connected) return;
        Diagnostics.log(context, "Calling the car: " + why);
        running.callWanted = true;
        running.stirred();
    }

    /** Switched off: ends the link as well. */
    static synchronized void end() {
        HOLDERS.clear();
        if (running == null) return;
        running.ended = true;
        running.selector.wakeup();
        running.endSession("switched off");
    }

    static synchronized boolean isRunning() { return running != null; }
    private static boolean held() { synchronized (CarLink.class) { return !HOLDERS.isEmpty(); } }

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { wifi(); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) { wifi(); }
        // Android ends a connection whose address is gone, so a running link hears of this by itself.
        @Override public void onLost(Network network) { wifi(); }
        private void wifi() { wifiChanged = true; stirred(); }
    };

    private final BroadcastReceiver androidAuto = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) { call(context, "Android Auto's connection changed"); }
    };

    private final ConnectivityManager.NetworkCallback mobileCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            synchronized (CarLink.this) { mobile = network; CarLink.this.notifyAll(); }
            Diagnostics.log(context, "Mobile data available: " + network);
            if (session == null) { callWanted = true; stirred(); }
        }
        @Override public void onLost(Network network) {
            synchronized (CarLink.this) {
                if (!network.equals(mobile)) return;
                mobile = null;
            }
            endSession("mobile data lost");
        }
    };

    /** Awake long enough for the thread to act, also with the screen off. */
    private void stirred() {
        if (session != null) return;
        searchWake.acquire(10000);
        selector.wakeup();
    }

    private void endSession(String why) {
        RelaySession current = session;
        if (current != null) current.stop(why);
    }

    @Override public void run() {
        boolean released = false;
        Log.setDiagnosticSink(message -> log("Relay: " + message));
        try {
            networks.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build(), wifiCallback);
            IntentFilter filter = new IntentFilter(AA_CONNECTION);
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(androidAuto, filter, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(androidAuto, filter);
            Waiting car;
            while ((car = search()) != null) carry(car);
            released = true;
        } catch (IOException | RuntimeException e) {
            log("Link stopped: " + e);
        } finally {
            for (SelectionKey key : selector.keys()) close(key);
            releaseMobile();
            unregister();
            if (searchWake.isHeld()) searchWake.release();
            LinkState.idle(context);
            synchronized (CarLink.class) {
                running = null;
                // Held again while this one was ending. After an error the next event starts a new one.
                if (released && !HOLDERS.isEmpty()) hold(context, HOLDERS.iterator().next());
            }
        }
    }

    private void unregister() {
        try { networks.unregisterNetworkCallback(wifiCallback); } catch (IllegalArgumentException notRegistered) { /* fine */ }
        try { context.unregisterReceiver(androidAuto); } catch (IllegalArgumentException notRegistered) { /* fine */ }
        try { selector.close(); } catch (IOException e) { log("Selector: " + e); }
    }

    /* ---- The search ---- */

    /** A connection that has not said hello yet, or our call that has not been answered. */
    private static final class Waiting {
        final SocketChannel channel;
        final WifiCandidates.Endpoint endpoint;
        final InetAddress peer;
        final boolean ours, onNetwork;
        final ByteBuffer hello = ByteBuffer.allocate(Protocol.HELLO_LENGTH);

        Waiting(SocketChannel channel, WifiCandidates.Endpoint endpoint, InetAddress peer, boolean ours, boolean onNetwork) {
            this.channel = channel; this.endpoint = endpoint; this.peer = peer; this.ours = ours; this.onNetwork = onNetwork;
        }

        @Override public String toString() { return (ours ? "our call to " : "call from ") + peer.getHostAddress(); }
    }

    /** Sleeps until a car said hello. Null: nobody holds the search any more. */
    private Waiting search() throws IOException {
        while (held()) {
            if (wifiChanged || callWanted) {
                boolean call = callWanted;
                wifiChanged = callWanted = false;
                look(call);
            }
            selector.select();
            Waiting car = null;
            for (SelectionKey key : selector.selectedKeys()) {
                if (!key.isValid()) continue;
                if (key.isAcceptable()) accept(key);
                else if (car == null && ready(key)) car = (Waiting) key.attachment();
            }
            selector.selectedKeys().clear();
            if (car != null) return car;
        }
        return null;
    }

    /** Listens on the Wi-Fi addresses there are now, and calls the car on the new ones, or on all. */
    private void look(boolean callAll) throws IOException {
        List<WifiCandidates.Endpoint> endpoints = WifiCandidates.find(context, networks);
        report(endpoints);
        List<WifiCandidates.Endpoint> fresh = new ArrayList<>(endpoints);
        for (SelectionKey key : selector.keys()) {
            if (!key.isValid() || !(key.attachment() instanceof WifiCandidates.Endpoint)) continue;
            WifiCandidates.Endpoint listening = (WifiCandidates.Endpoint) key.attachment();
            if (!fresh.removeIf(listening::same)) close(key);
        }
        for (WifiCandidates.Endpoint endpoint : fresh) listen(endpoint);
        for (WifiCandidates.Endpoint endpoint : callAll ? endpoints : fresh)
            for (InetAddress peer : endpoint.peers) call(endpoint, peer, endpoint.network != null);
        if (mobileMissing()) return; // the app says so until it is back
        if (endpoints.isEmpty()) LinkState.set(context, "Waiting for car Wi-Fi", "The link starts when the phone joins the car's Wi-Fi.");
        else LinkState.set(context, "Waiting for Android Auto", "The link starts when the head unit's tunnel is enabled.",
                endpoints.get(0).local.getHostAddress(), endpoints.get(0).peers.get(0).getHostAddress(), false);
    }

    private void listen(WifiCandidates.Endpoint endpoint) throws IOException {
        ServerSocketChannel server = ServerSocketChannel.open();
        try {
            server.socket().setReuseAddress(true);
            server.socket().bind(new InetSocketAddress(endpoint.local, Protocol.PORT));
            server.configureBlocking(false);
            server.register(selector, SelectionKey.OP_ACCEPT, endpoint);
        } catch (IOException e) {
            server.close();
            log("Cannot listen on " + endpoint.local.getHostAddress() + ": " + e);
        }
    }

    private void call(WifiCandidates.Endpoint endpoint, InetAddress peer, boolean onNetwork) throws IOException {
        for (SelectionKey key : selector.keys()) {
            if (!key.isValid() || !(key.attachment() instanceof Waiting)) continue;
            Waiting other = (Waiting) key.attachment();
            if (!other.ours || !other.peer.equals(peer)) continue;
            if (other.channel.isConnected()) return; // the car has it, and says hello when it wants
            close(key);
        }
        SocketChannel channel = SocketChannel.open();
        Waiting waiting = new Waiting(channel, endpoint, peer, true, onNetwork);
        try {
            channel.configureBlocking(false);
            if (onNetwork) endpoint.network.bindSocket(channel.socket());
            channel.socket().bind(new InetSocketAddress(endpoint.local, 0));
            boolean connected = channel.connect(new InetSocketAddress(peer, Protocol.PORT));
            channel.register(selector, connected ? SelectionKey.OP_READ : SelectionKey.OP_CONNECT, waiting);
        } catch (IOException e) {
            channel.close();
            failed(waiting, e);
        }
    }

    private void failed(Waiting waiting, IOException e) throws IOException {
        log(waiting + (waiting.onNetwork ? " over its network" : "") + ": " + e);
        // Android may refuse an app its Wi-Fi network object while the address itself works.
        if (waiting.ours && waiting.onNetwork && !waiting.channel.isConnected()) call(waiting.endpoint, waiting.peer, false);
    }

    private void accept(SelectionKey key) throws IOException {
        WifiCandidates.Endpoint endpoint = (WifiCandidates.Endpoint) key.attachment();
        SocketChannel channel = ((ServerSocketChannel) key.channel()).accept();
        if (channel == null) return;
        InetAddress peer = channel.socket().getInetAddress();
        if (!endpoint.peers.contains(peer) || selector.keys().size() >= MAX_WAITING) {
            log("Refused a call from " + peer.getHostAddress() + "; the car is expected at " + endpoint.peers);
            channel.close();
            return;
        }
        channel.configureBlocking(false);
        channel.register(selector, SelectionKey.OP_READ, new Waiting(channel, endpoint, peer, false, false));
    }

    /** True once the car has said its hello. */
    private boolean ready(SelectionKey key) throws IOException {
        Waiting waiting = (Waiting) key.attachment();
        try {
            if (key.isConnectable()) {
                if (waiting.channel.finishConnect()) key.interestOps(SelectionKey.OP_READ);
                return false;
            }
            if (waiting.channel.read(waiting.hello) < 0) throw new EOFException("not wanted now");
            if (waiting.hello.hasRemaining()) return false;
            if (!Protocol.isHello(waiting.hello.array())) throw new IOException("not YAWL AA Tunnel");
            return true;
        } catch (IOException e) {
            failed(waiting, e);
            close(key);
            return false;
        }
    }

    private void close(SelectionKey key) {
        key.cancel();
        try { key.channel().close(); } catch (IOException e) { log("Close: " + e); }
    }

    /** The other calls are over once one car is the link. The listeners stay, so that afterwards no address counts as new. */
    private void take(Waiting car) throws IOException {
        for (SelectionKey key : selector.keys()) {
            if (key.attachment() == car) key.cancel();
            else if (key.attachment() instanceof Waiting) close(key);
        }
        selector.selectNow(); // lets go of the cancelled keys, so that the session can have the channel
    }

    private void report(List<WifiCandidates.Endpoint> endpoints) {
        StringBuilder found = new StringBuilder();
        for (WifiCandidates.Endpoint endpoint : endpoints) found.append(found.length() > 0 ? "; " : "").append(endpoint.description());
        String current = found.length() == 0 ? "no usable Wi-Fi address" : found.toString();
        if (current.equals(inventory)) return;
        inventory = current;
        log("Wi-Fi: " + current);
        log(WifiCandidates.inventory(context, networks));
    }

    /* ---- The link ---- */

    private void carry(Waiting car) throws IOException {
        take(car);
        String local = car.endpoint.local.getHostAddress(), peer = car.peer.getHostAddress();
        String how = car.ours ? "phone called" : "car called";
        log("The car said hello (" + how + "), phone=" + local + ", car=" + peer);
        linkWake.acquire();
        RelayService.linked(context, true);
        long began = SystemClock.elapsedRealtime();
        boolean noMobile = false;
        try {
            Network network = awaitMobile();
            if (network == null) {
                noMobile = true;
                LinkState.set(context, "No mobile data", "The car is ready. The link starts when the phone has mobile data.", local, peer, false);
                return;
            }
            car.channel.write(ByteBuffer.wrap(Protocol.hello()));
            LinkState.set(context, "Head unit connected", "Relaying mobile internet over Wi-Fi (" + how + ").", local, peer, true);
            RelaySession relay = new RelaySession(car.channel, new SocketBinder() {
                @Override public void bind(Socket outbound) throws IOException { network.bindSocket(outbound); }
                @Override public void bind(DatagramSocket outbound) throws IOException { network.bindSocket(outbound); }
            });
            session = relay;
            if (!network.equals(mobileNow())) relay.stop("mobile data lost");
            if (ended) relay.stop("switched off");
            String why = relay.run();
            noMobile = !network.equals(mobileNow());
            log("Link ended: " + why);
        } catch (IOException | RuntimeException e) {
            log("Link failed: " + e);
        } finally {
            session = null;
            car.channel.close();
            boolean mobileBack = mobileNow() != null;
            if (mobileBack) releaseMobile(); // else it is still asked for, and its coming is the next event
            // Listen again, and call back after a link that worked. After a short one something has to happen first.
            wifiChanged = true;
            callWanted = noMobile ? mobileBack : SystemClock.elapsedRealtime() - began > Protocol.DEAD_MS;
            RelayService.linked(context, false);
            linkWake.release();
        }
    }

    private synchronized Network mobileNow() { return mobile; }
    private synchronized boolean mobileMissing() { return mobileWanted && mobile == null; }

    private synchronized Network awaitMobile() {
        if (!mobileWanted) {
            mobileWanted = true;
            networks.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), mobileCallback);
        }
        long until = SystemClock.elapsedRealtime() + MOBILE_MS, left;
        while (mobile == null && (left = until - SystemClock.elapsedRealtime()) > 0) {
            try { wait(left); } catch (InterruptedException e) { return null; }
        }
        return mobile;
    }

    private synchronized void releaseMobile() {
        if (!mobileWanted) return;
        mobileWanted = false;
        mobile = null;
        networks.unregisterNetworkCallback(mobileCallback);
    }

    private void log(String message) { Diagnostics.log(context, message); }
}
