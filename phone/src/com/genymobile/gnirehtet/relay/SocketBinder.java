package com.genymobile.gnirehtet.relay;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;

/** The companion supplies the cellular network for each outbound socket. */
public interface SocketBinder {
    void bind(Socket socket) throws IOException;
    void bind(DatagramSocket socket) throws IOException;
}
