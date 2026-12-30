/*
 * Part of YAWL AA Tunnel, copyright (C) 2026 Alex Kozler: written for it, not part of Gnirehtet. AGPL-3.0, see LICENSE.
 */

package com.genymobile.gnirehtet.relay;

import com.yawl.aatunnel.Protocol;
import java.io.IOException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;

/** One link with the head unit and every socket that it opens on mobile data. */
public final class RelaySession {
    private final SocketChannel tunnel;
    private final SocketBinder binder;
    private final Selector selector;
    private volatile String ended;

    public RelaySession(SocketChannel tunnel, SocketBinder binder) throws IOException {
        this.tunnel = tunnel;
        this.binder = binder;
        tunnel.configureBlocking(false);
        tunnel.socket().setTcpNoDelay(true); // else small packets wait for the last one's acknowledgement
        selector = Selector.open();
    }

    /** Ends the link, from any thread. */
    public void stop(String why) {
        ended = why;
        selector.wakeup();
    }

    /** Carries traffic until the link ends, and says why it did. */
    public String run() throws IOException {
        Client client = new Client(selector, tunnel, binder, ignored -> {});
        try {
            while (ended == null) {
                // The only clock: nothing says that a head unit is gone without a word.
                long now = System.nanoTime();
                if (client.idleMillis(now) >= Protocol.DEAD_MS) return "nothing heard from the head unit";
                selector.select(client.beat(now));
                for (SelectionKey key : selector.selectedKeys()) {
                    if (key.isValid()) ((SelectionHandler) key.attachment()).onReady(key);
                }
                selector.selectedKeys().clear();
                if (client.isClosed()) return "the connection to the head unit closed";
            }
            return ended;
        } finally {
            client.close();
            selector.close();
        }
    }
}
