package com.yawl.aatunnel.hu;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** Our line to the root service (native/internet.c): it says what the link does whenever that changes. */
final class Daemon {
    /** What we send, one letter each: tell me the state, look again now, Android Auto has ended. */
    static final char WATCH = 'w', LOOK = 'l', ENDED = 'e';
    private static final String SOCKET = "yawl.aa.tunnel";
    private static final String RUNTIME = MainActivity.BASE + "/runtime";

    interface Listener {
        /** On the main thread. An empty map: the service is not running. */
        void state(Map<String, String> state);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private LocalSocket line; // null while the service is away
    private FileObserver starting;

    Daemon(Listener listener) { this.listener = listener; }

    /** A word to the service. False: it is not running, and looks by itself when it starts. */
    static boolean tell(char what) {
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(SOCKET));
            socket.getOutputStream().write(what); // no flush: KitKat's waits until the other side has read
            return true;
        } catch (IOException e) {
            Log.i("YawlAATunnel", "Service not running: " + e);
            return false;
        } finally {
            close(socket);
        }
    }

    void open() {
        // The service writes this file once it listens.
        starting = new FileObserver(RUNTIME, FileObserver.CLOSE_WRITE) {
            @Override public void onEvent(int event, String path) {
                if ("ready".equals(path)) main.post(() -> { if (starting != null) connect(); });
            }
        };
        starting.startWatching();
        connect();
    }

    void close() {
        starting.stopWatching();
        starting = null;
        LocalSocket old = line;
        line = null;
        if (old != null) close(old);
    }

    private void connect() {
        if (line != null) return;
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(SOCKET));
            socket.getOutputStream().write(WATCH);
        } catch (IOException e) {
            close(socket);
            listener.state(Collections.<String, String>emptyMap());
            return;
        }
        line = socket;
        new Thread(() -> listen(socket), "yawl-state").start();
    }

    private void listen(LocalSocket socket) {
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
            Map<String, String> state = new HashMap<String, String>();
            for (String text; (text = in.readLine()) != null;) {
                int equal = text.indexOf('=');
                if (equal > 0) state.put(text.substring(0, equal), text.substring(equal + 1));
                if (!text.isEmpty()) continue;
                Map<String, String> whole = state;
                state = new HashMap<String, String>();
                main.post(() -> { if (line == socket) listener.state(whole); });
            }
        } catch (IOException e) {
            Log.i("YawlAATunnel", "Service line: " + e);
        }
        main.post(() -> {
            if (line != socket) return;
            line = null;
            close(socket);
            listener.state(Collections.<String, String>emptyMap());
        });
    }

    private static void close(LocalSocket socket) {
        // KitKat's close alone leaves a thread that reads asleep.
        try { socket.shutdownInput(); } catch (IOException notConnected) { /* nothing reads */ }
        try { socket.close(); } catch (IOException e) { Log.i("YawlAATunnel", "Close: " + e); }
    }
}
