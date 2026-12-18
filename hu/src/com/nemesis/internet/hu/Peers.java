package com.nemesis.internet.hu;

import com.nemesis.internet.Routes;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Reads local IPv4 peers without depending on any particular projection package. */
final class Peers {
    static final String DEFAULT_PORTS = "40515, 5277";
    private Peers() {}

    static final class Local {
        final String name;
        final InetAddress address;
        final Routes.Prefix prefix;
        Local(String name, InetAddress address, int prefixLength) {
            this.name = name;
            this.address = address;
            prefix = new Routes.Prefix(address.getHostAddress(), prefixLength);
        }
        boolean wifi() {
            String value = name.toLowerCase(Locale.US);
            return value.startsWith("wlan") || value.startsWith("ap") || value.startsWith("p2p")
                    || value.startsWith("wifi") || value.startsWith("softap");
        }
    }

    static List<Local> locals() {
        List<Local> result = new ArrayList<Local>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return result;
            for (NetworkInterface network : Collections.list(interfaces)) {
                String name = network.getName();
                if (!network.isUp() || network.isLoopback() || name.startsWith("tun") || name.startsWith("tap")) continue;
                for (InterfaceAddress link : network.getInterfaceAddresses()) {
                    if (!(link.getAddress() instanceof Inet4Address)) continue;
                    int prefix = link.getNetworkPrefixLength();
                    if (prefix <= 0 || prefix > 32) continue;
                    result.add(new Local(name, link.getAddress(), prefix));
                }
            }
        } catch (IOException ignored) {}
        return result;
    }

    private static boolean onWifi(String address, List<Local> locals) {
        try {
            long value = Routes.parse(address);
            for (Local local : locals) {
                if (local.wifi() && local.prefix.contains(value) && !local.address.getHostAddress().equals(address)) return true;
            }
        } catch (IllegalArgumentException ignored) {}
        return false;
    }

    static int[] parsePorts(String value) {
        String[] fields = value.trim().split("[,\\s]+");
        if (fields.length == 0 || fields.length > 8) throw new IllegalArgumentException("Enter one to eight TCP ports");
        int[] ports = new int[fields.length];
        for (int i = 0; i < fields.length; i++) {
            ports[i] = Integer.parseInt(fields[i]);
            if (ports[i] < 1 || ports[i] > 65535) throw new IllegalArgumentException("Invalid TCP port");
        }
        return ports;
    }

    private static String ipv4(String token) {
        if (token.length() == 32 && token.substring(0, 24).equalsIgnoreCase("0000000000000000FFFF0000")) token = token.substring(24);
        if (token.length() != 8) return null;
        return Routes.format(Integer.reverseBytes((int) Long.parseLong(token, 16)) & 0xffffffffL);
    }

    static List<String> projectionPeers(int[] ports, String manual) {
        LinkedHashSet<String> result = new LinkedHashSet<String>();
        List<Local> locals = locals();
        for (String path : new String[] {"/proc/net/tcp", "/proc/net/tcp6"}) {
            try (BufferedReader tcp = new BufferedReader(new FileReader(path))) {
                String line;
                while ((line = tcp.readLine()) != null) {
                    String[] fields = line.trim().split("\\s+");
                    if (fields.length < 4 || !"01".equals(fields[3])) continue;
                    String[] local = fields[1].split(":"), remote = fields[2].split(":");
                    if (local.length != 2 || remote.length != 2) continue;
                    int port = Integer.parseInt(local[1], 16);
                    boolean match = false;
                    for (int requested : ports) match |= requested == port;
                    if (!match) continue;
                    String address = ipv4(remote[0]);
                    if (address == null) continue;
                    if (manual.isEmpty() ? onWifi(address, locals) : manual.equals(address)) result.add(address);
                }
            } catch (IOException | RuntimeException ignored) {}
        }
        return new ArrayList<String>(result);
    }

    static List<String> candidates(String manual, boolean requireAa, int[] ports) {
        if (requireAa) return projectionPeers(ports, manual);
        LinkedHashSet<String> result = new LinkedHashSet<String>();
        if (!manual.isEmpty()) {
            result.add(manual);
            return new ArrayList<String>(result);
        }
        result.addAll(projectionPeers(ports, manual));
        List<Local> locals = locals();
        try (BufferedReader arp = new BufferedReader(new FileReader("/proc/net/arp"))) {
            String line;
            while ((line = arp.readLine()) != null) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length < 6 || !"0x2".equals(fields[2])) continue;
                for (Local local : locals) {
                    if (local.wifi() && local.name.equals(fields[5]) && onWifi(fields[0], locals)) {
                        result.add(fields[0]);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {}
        return new ArrayList<String>(result);
    }

    static InetAddress sourceFor(String peer) {
        long ip = Routes.parse(peer);
        InetAddress fallback = null;
        for (Local local : locals()) {
            if (!local.prefix.contains(ip)) continue;
            if (local.wifi()) return local.address;
            fallback = local.address;
        }
        return fallback;
    }

    static List<Routes.Prefix> connectedPrefixes(String peer) {
        List<Routes.Prefix> prefixes = new ArrayList<Routes.Prefix>();
        prefixes.add(new Routes.Prefix(peer, 32));
        for (Local local : locals()) prefixes.add(local.prefix);
        return prefixes;
    }
}
