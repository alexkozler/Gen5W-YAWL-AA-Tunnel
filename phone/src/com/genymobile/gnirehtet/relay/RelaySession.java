package com.genymobile.gnirehtet.relay;

import com.nemesis.internet.Protocol;
import java.io.IOException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.function.BooleanSupplier;

/** Owns one HU connection, including every cellular socket it opens. */
public final class RelaySession {
    private RelaySession() {}

    public static void run(SocketChannel tunnel, SocketBinder binder, BooleanSupplier active) throws IOException {
        tunnel.configureBlocking(false);
        try (Selector selector = Selector.open()) {
            Client client = new Client(selector, tunnel, binder, ignored -> {});
            long cleaned = System.nanoTime();
            try {
                while (active.getAsBoolean() && !client.isClosed()) {
                    selector.select(1000);
                    Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
                    while (keys.hasNext()) {
                        SelectionKey key = keys.next();
                        keys.remove();
                        if (key.isValid()) ((SelectionHandler) key.attachment()).onReady(key);
                    }
                    long now = System.nanoTime();
                    if (client.isClosed() || client.idleMillis(now) >= Protocol.DEAD_MS) break;
                    client.sendHeartbeat(now);
                    if (now - cleaned >= 30_000_000_000L) {
                        client.cleanExpiredConnections();
                        cleaned = now;
                    }
                }
            } finally {
                client.close();
            }
        }
    }
}
