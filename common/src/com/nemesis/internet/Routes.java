package com.nemesis.internet;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** IPv4 CIDRs for internet-only tunneling. Local/vehicle networks stay direct. */
public final class Routes {
    public static final String[] LOCAL = {
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
        "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.168.0.0/16",
        "198.18.0.0/15", "224.0.0.0/3"
    };
    private static final List<Prefix> LOCAL_PREFIXES = localPrefixes();

    private Routes() {}

    public static long parse(String address) {
        String[] parts = address.split("\\.", -1);
        if (parts.length != 4) throw new IllegalArgumentException("Use an IPv4 address");
        long value = 0;
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}")) throw new IllegalArgumentException("Invalid IPv4 address");
            int n = Integer.parseInt(part);
            if (n > 255) throw new IllegalArgumentException("Invalid IPv4 address");
            value = (value << 8) | n;
        }
        return value;
    }

    public static String format(long value) {
        return ((value >>> 24) & 255) + "." + ((value >>> 16) & 255) + "."
                + ((value >>> 8) & 255) + "." + (value & 255);
    }

    public static InetAddress address(String value) throws UnknownHostException {
        long ip = parse(value);
        return InetAddress.getByAddress(new byte[] {(byte) (ip >>> 24), (byte) (ip >>> 16),
                (byte) (ip >>> 8), (byte) ip});
    }

    public static final class Prefix {
        public final long start;
        public final int length;

        public Prefix(String ip, int length) {
            this(parse(ip), length);
        }

        private Prefix(long ip, int length) {
            if (length < 0 || length > 32) throw new IllegalArgumentException("Invalid prefix");
            this.length = length;
            this.start = ip & (0xffffffffL << (32 - length));
        }

        public long end() { return start + (1L << (32 - length)) - 1; }
        public boolean contains(long address) { return start <= address && address <= end(); }
        public String ip() { return format(start); }
        @Override public String toString() { return ip() + "/" + length; }
    }

    private static List<Prefix> localPrefixes() {
        List<Prefix> result = new ArrayList<Prefix>();
        for (String cidr : LOCAL) {
            String[] split = cidr.split("/");
            result.add(new Prefix(split[0], Integer.parseInt(split[1])));
        }
        return result;
    }

    public static boolean isPublic(long address) {
        for (Prefix prefix : LOCAL_PREFIXES) if (prefix.contains(address)) return false;
        return true;
    }

    public static List<Prefix> internetRoutes(Collection<Prefix> connected) {
        List<Prefix> exclusions = new ArrayList<Prefix>(LOCAL_PREFIXES);
        exclusions.addAll(connected);
        List<Prefix> result = new ArrayList<Prefix>();
        subtract(new Prefix(0, 0), exclusions, result);
        return result;
    }

    private static void subtract(Prefix range, List<Prefix> exclusions, List<Prefix> result) {
        boolean overlap = false;
        for (Prefix local : exclusions) {
            if (local.start <= range.start && local.end() >= range.end()) return;
            overlap |= local.start <= range.end() && local.end() >= range.start;
        }
        if (!overlap) {
            result.add(range);
            return;
        }
        int length = range.length + 1;
        subtract(new Prefix(range.start, length), exclusions, result);
        subtract(new Prefix(range.start + (1L << (32 - length)), length), exclusions, result);
    }
}
