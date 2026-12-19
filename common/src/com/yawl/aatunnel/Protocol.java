package com.yawl.aatunnel;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.Arrays;

/** Versioned link setup, followed by Gnirehtet IPv4 packet framing. */
public final class Protocol {
    public static final int PORT = 39831;
    public static final int MTU = 16384;
    public static final int HEARTBEAT_MS = 5000;
    public static final int DEAD_MS = 25000;
    private static final byte[] MAGIC = "YAWLAA01".getBytes(Charset.forName("US-ASCII"));
    private static final byte[] HEARTBEAT = new byte[20];
    static {
        HEARTBEAT[0] = 0x45;
        HEARTBEAT[3] = 20;
        HEARTBEAT[9] = (byte) 253;
    }
    private Protocol() {}
    private static void expectMagic(DataInputStream in) throws IOException {
        byte[] bytes = new byte[MAGIC.length];
        in.readFully(bytes);
        if (!Arrays.equals(bytes, MAGIC)) throw new IOException("Unrecognized YAWL AA Tunnel protocol");
    }
    public static void connectClient(Socket socket) throws IOException {
        socket.setSoTimeout(5000);
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.write(MAGIC); out.flush(); expectMagic(in);
        socket.setSoTimeout(DEAD_MS);
    }
    public static void receiveClientHello(Socket socket) throws IOException {
        socket.setSoTimeout(3000);
        expectMagic(new DataInputStream(socket.getInputStream()));
    }
    public static void respondServerHello(Socket socket) throws IOException {
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.write(MAGIC); out.flush();
        socket.setSoTimeout(0);
    }
    public static byte[] heartbeat() { return HEARTBEAT.clone(); }
    public static boolean isHeartbeat(byte[] bytes, int length) { return length == 20 && (bytes[9] & 255) == 253; }
    public static int packetLength(byte[] header) throws IOException {
        int size = ((header[2] & 255) << 8) | (header[3] & 255);
        int ihl = (header[0] & 15) * 4;
        if ((header[0] & 240) != 64 || ihl < 20 || size < ihl || size > 65535) throw new IOException("Invalid IPv4 packet framing");
        return size;
    }
}
