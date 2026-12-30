/*
 * Part of YAWL AA Tunnel, copyright (C) 2026 Alex Kozler: written for it, not part of Gnirehtet. AGPL-3.0, see LICENSE.
 */

package com.genymobile.gnirehtet.relay;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;

/** The companion supplies the cellular network for each outbound socket. */
public interface SocketBinder {
    void bind(Socket socket) throws IOException;
    void bind(DatagramSocket socket) throws IOException;
}
