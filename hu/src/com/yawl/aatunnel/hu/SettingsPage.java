package com.yawl.aatunnel.hu;

import android.content.SharedPreferences;
import android.view.View;
import com.yawl.aatunnel.Routes;
import com.yawl.aatunnel.Settings;
import java.util.ArrayList;
import java.util.List;

/** The YAWL settings rows and the two optional network overrides. */
final class SettingsPage extends Page {
    static final String DEFAULT_PORTS = "40515, 5277";

    SettingsPage(MainActivity a) { super(a); }
    @Override String name() { return "Settings"; }
    @Override View make() { return list(); }

    @Override void refresh() {
        SharedPreferences prefs = Settings.get(a);
        boolean enabled = prefs.getBoolean(Settings.ENABLED, false);
        boolean requireAa = prefs.getBoolean(Settings.REQUIRE_AA, true);
        String host = prefs.getString(Settings.HOST, "");
        String ports = prefs.getString(Settings.PORTS, DEFAULT_PORTS);

        List<Row> out = new ArrayList<Row>();
        out.add(Row.head("Automatic connection"));
        Row onlyAa = Row.tall("Only while Android Auto is active", "Start and stop the tunnel with wireless Android Auto.").box(requireAa);
        if (!enabled) onlyAa.tap(() -> {
            if (Settings.get(a).getBoolean(Settings.ENABLED, false)) return;
            if (!prefs.edit().putBoolean(Settings.REQUIRE_AA, !requireAa).commit()) a.note(this, "Could not save the setting.");
            refresh();
        });
        out.add(onlyAa);
        out.add(Row.head("Network overrides"));
        Row address = Row.tall("Phone Wi-Fi address", host.isEmpty() ? "Automatically detect the phone on the projection Wi-Fi." : host)
                .value(host.isEmpty() ? "Automatic" : "Manual", 0);
        Row projectionPorts = Row.tall("Projection TCP ports", ports);
        if (!enabled) {
            address.more(() -> a.open(new EntryPage(a, this, false, host)));
            projectionPorts.more(() -> a.open(new EntryPage(a, this, true, ports)));
        }
        out.add(address);
        out.add(projectionPorts);
        if (enabled) out.add(Row.note("Disable the link in Status to change these settings."));
        rows.show(out);
    }

    static String normalizeHost(String value) {
        return value.trim().isEmpty() ? "" : Routes.format(Routes.parse(value.trim()));
    }

    static String normalizePorts(String value) {
        String[] values = value.trim().split("[,\\s]+", -1);
        if (values.length == 0 || values.length > 8) throw new IllegalArgumentException();
        StringBuilder normalized = new StringBuilder();
        for (String item : values) {
            if (!item.matches("[0-9]{1,5}")) throw new IllegalArgumentException();
            int port = Integer.parseInt(item);
            if (port < 1 || port > 65535) throw new IllegalArgumentException();
            if (normalized.length() > 0) normalized.append(", ");
            normalized.append(port);
        }
        return normalized.toString();
    }
}
