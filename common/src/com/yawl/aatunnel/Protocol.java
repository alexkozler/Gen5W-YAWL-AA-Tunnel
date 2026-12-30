package com.yawl.aatunnel;

import java.nio.charset.Charset;
import java.util.Arrays;

/** What both ends of the link agree on: a hello from the car, the phone's answer, then plain IPv4 packets. native/internet.c has it too. */
public final class Protocol {
    public static final int PORT = 39831;
    public static final int HEARTBEAT_MS = 5000;
    public static final int DEAD_MS = 25000;
    public static final int HELLO_LENGTH = 8;
    private static final byte[] MAGIC = "YAWLAA01".getBytes(Charset.forName("US-ASCII"));
    private static final byte[] HEARTBEAT = new byte[20];
    static {
        HEARTBEAT[0] = 0x45;
        HEARTBEAT[3] = 20;
        HEARTBEAT[9] = (byte) 253;
    }
    private Protocol() {}
    public static byte[] hello() { return MAGIC.clone(); }
    public static boolean isHello(byte[] bytes) { return Arrays.equals(bytes, MAGIC); }
    /** An IPv4 packet with no content, of a protocol number kept for experiments. */
    public static byte[] heartbeat() { return HEARTBEAT.clone(); }
}
