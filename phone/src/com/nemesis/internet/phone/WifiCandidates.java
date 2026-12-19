package com.nemesis.internet.phone;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import com.nemesis.internet.Routes;
import com.nemesis.internet.Settings;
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

/** Android Auto may use a non-default or app-restricted local Wi-Fi network. */
final class WifiCandidates {
    static final class Endpoint {
        final Network network;
        final Inet4Address local;
        final int prefix;
        final String iface;
        final List<InetAddress> peers;
        final String origin;
        final boolean validated;
        Endpoint(Network network, Inet4Address local, int prefix, String iface,
                 List<InetAddress> peers, String origin, boolean validated) {
            this.network = network; this.local = local; this.prefix = prefix; this.iface = iface;
            this.peers = peers; this.origin = origin; this.validated = validated;
        }
        String description() {
            return iface + " " + local.getHostAddress() + "/" + prefix + " → " + peers
                    + " (" + origin + ", validated=" + validated + ")";
        }
    }

    private WifiCandidates() {}

    static List<Endpoint> find(Context context, ConnectivityManager cm) {
        List<Endpoint> found = new ArrayList<>();
        String override = Settings.get(context).getString(Settings.PEER, "");
        DhcpInfo dhcp = dhcp(context);
        try {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                LinkProperties props = cm.getLinkProperties(network);
                if (caps == null || props == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                for (LinkAddress link : props.getLinkAddresses()) {
                    if (!(link.getAddress() instanceof Inet4Address)) continue;
                    add(found, network, (Inet4Address)link.getAddress(), link.getPrefixLength(), props.getInterfaceName(),
                            props, dhcp, override, "Android Wi-Fi network " + network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                }
            }
        } catch (RuntimeException e) { android.util.Log.w("NemesisRelay", "Android network enumeration unavailable", e); }

        // Enumerate the actual IPv4 interfaces too. A projection Network may be hidden from
        // ConnectivityManager, while the OS still exposes its Wi-Fi interface/address.
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) for (NetworkInterface iface : Collections.list(interfaces)) {
                if (!iface.isUp() || !wifiName(iface.getName())) continue;
                for (InterfaceAddress link : iface.getInterfaceAddresses()) {
                    if (!(link.getAddress() instanceof Inet4Address)) continue;
                    add(found, null, (Inet4Address)link.getAddress(), link.getNetworkPrefixLength(), iface.getName(),
                            null, dhcp, override, "interface fallback", false);
                }
            }
        } catch (Exception e) { android.util.Log.w("NemesisRelay", "Interface enumeration unavailable", e); }

        // On older/modified Android devices the DHCP data can be accessible independently.
        if (dhcp != null && dhcp.ipAddress != 0) {
            try {
                InetAddress address = fromDhcp(dhcp.ipAddress);
                int prefix = dhcp.netmask != 0 ? Integer.bitCount(dhcp.netmask) : 24;
                if (address instanceof Inet4Address) add(found, null, (Inet4Address)address, prefix, "Wi-Fi DHCP",
                        null, dhcp, override, "DHCP fallback", false);
            } catch (Exception ignored) {}
        }
        int wifiIp = connectionInfoIp(context);
        if (wifiIp != 0) {
            try {
                InetAddress address = fromDhcp(wifiIp);
                if (address instanceof Inet4Address) add(found, null, (Inet4Address)address, 24, "Wi-Fi info", null,
                        dhcp, override, "Wi-Fi info fallback", false);
            } catch (Exception ignored) {}
        }
        // Prefer the local-only network, then the familiar Gen5W subnet, then other Wi-Fi links.
        found.sort((a, b) -> Integer.compare(score(b), score(a)));
        return found;
    }

    static String inventory(Context context, ConnectivityManager cm) {
        StringBuilder out = new StringBuilder("Networks:");
        try {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                LinkProperties props = cm.getLinkProperties(network);
                if (caps == null || props == null) continue;
                out.append(" [").append(network).append(" wifi=").append(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                        .append(" cell=").append(caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
                        .append(" validated=").append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        .append(" restricted=").append(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED))
                        .append(" iface=").append(props.getInterfaceName()).append(" addresses=").append(props.getLinkAddresses())
                        .append(" routes=").append(props.getRoutes()).append(']');
            }
            out.append(" interfaces:");
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) for (NetworkInterface iface : Collections.list(interfaces)) {
                if (iface.isLoopback()) continue;
                out.append(" [").append(iface.getName()).append(" ").append(iface.getInterfaceAddresses()).append(']');
            }
            DhcpInfo dhcp = dhcp(context);
            if (dhcp != null && dhcp.ipAddress != 0) {
                out.append(" DHCP ip=").append(fromDhcp(dhcp.ipAddress).getHostAddress());
                out.append(" gateway=").append(fromDhcp(dhcp.gateway).getHostAddress());
                out.append(" server=").append(fromDhcp(dhcp.serverAddress).getHostAddress());
            } else out.append(" DHCP unavailable");
            int wifiIp = connectionInfoIp(context);
            if (wifiIp != 0) out.append(" Wi-Fi-info ip=").append(fromDhcp(wifiIp).getHostAddress());
        } catch (Exception e) { out.append(" inventory error=").append(e); }
        return out.toString();
    }

    private static int score(Endpoint e) {
        int value = e.validated ? 0 : 4;
        if (e.local.getHostAddress().startsWith("192.168.0.")) value += 3;
        if (e.network != null) value += 2;
        return value;
    }

    private static boolean wifiName(String name) {
        if (name == null) return false;
        name = name.toLowerCase(Locale.US);
        return name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("p2p") || name.startsWith("wifi") || name.startsWith("ap");
    }

    private static DhcpInfo dhcp(Context context) {
        try {
            WifiManager manager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return manager == null ? null : manager.getDhcpInfo();
        } catch (RuntimeException e) { return null; }
    }

    private static int connectionInfoIp(Context context) {
        try {
            WifiManager manager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            android.net.wifi.WifiInfo info = manager == null ? null : manager.getConnectionInfo();
            return info == null ? 0 : info.getIpAddress();
        } catch (RuntimeException e) { return 0; }
    }

    private static InetAddress fromDhcp(int ip) throws Exception {
        return InetAddress.getByAddress(new byte[] {(byte) ip, (byte)(ip >>> 8), (byte)(ip >>> 16), (byte)(ip >>> 24)});
    }

    private static void add(List<Endpoint> found, Network network, Inet4Address local, int prefix, String iface,
                            LinkProperties props, DhcpInfo dhcp, String override, String origin, boolean validated) {
        if (local.isLoopbackAddress() || local.isAnyLocalAddress() || prefix <= 0 || prefix > 32) return;
        for (Endpoint existing : found) if (existing.local.equals(local)) return;
        Routes.Prefix subnet = new Routes.Prefix(local.getHostAddress(), prefix);
        LinkedHashSet<InetAddress> peers = new LinkedHashSet<>();
        try {
            if (!override.isEmpty()) {
                addPeer(peers, local, subnet, Routes.address(override));
            } else {
                if (props != null) {
                    if (Build.VERSION.SDK_INT >= 30) addPeer(peers, local, subnet, props.getDhcpServerAddress());
                    for (RouteInfo route : props.getRoutes()) if (route.isDefaultRoute()) addPeer(peers, local, subnet, route.getGateway());
                }
                if (dhcp != null && dhcp.ipAddress != 0 && local.equals(fromDhcp(dhcp.ipAddress))) {
                    if (dhcp.serverAddress != 0) addPeer(peers, local, subnet, fromDhcp(dhcp.serverAddress));
                    if (dhcp.gateway != 0) addPeer(peers, local, subnet, fromDhcp(dhcp.gateway));
                }
                if (prefix < 31) addPeer(peers, local, subnet, Routes.address(Routes.format(subnet.start + 1)));
            }
        } catch (Exception ignored) {}
        if (!peers.isEmpty()) found.add(new Endpoint(network, local, prefix, iface == null ? "Wi-Fi" : iface,
                new ArrayList<>(peers), origin, validated));
    }

    private static void addPeer(LinkedHashSet<InetAddress> peers, Inet4Address local, Routes.Prefix subnet, InetAddress peer) {
        if (!(peer instanceof Inet4Address) || peer.equals(local) || peer.isAnyLocalAddress() || peer.isLoopbackAddress()) return;
        if (subnet.length == 32 || subnet.contains(Routes.parse(peer.getHostAddress()))) peers.add(peer);
    }

    static boolean stillPresent(Context context, ConnectivityManager cm, Endpoint endpoint) {
        if (endpoint.network != null) {
            LinkProperties props = cm.getLinkProperties(endpoint.network);
            if (props != null) for (LinkAddress address : props.getLinkAddresses()) if (endpoint.local.equals(address.getAddress())) return true;
        }
        try {
            NetworkInterface iface = NetworkInterface.getByInetAddress(endpoint.local);
            if (iface != null && iface.isUp() && wifiName(iface.getName())) return true;
            DhcpInfo dhcp = dhcp(context);
            if (dhcp != null && dhcp.ipAddress != 0 && endpoint.local.equals(fromDhcp(dhcp.ipAddress))) return true;
            int info = connectionInfoIp(context);
            return info != 0 && endpoint.local.equals(fromDhcp(info));
        } catch (Exception e) { return false; }
    }
}
