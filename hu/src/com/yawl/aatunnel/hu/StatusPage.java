package com.yawl.aatunnel.hu;

import android.content.SharedPreferences;
import android.os.Handler;
import android.view.View;
import android.widget.LinearLayout;
import com.yawl.aatunnel.Settings;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Live status, with the YAWL title-bar controls and one list row per fact. */
final class StatusPage extends Page {
    private final Handler handler = new Handler();
    private Btn toggle, test;
    private boolean connected, testing;
    private String testResult = "";
    private int testColor;

    StatusPage(MainActivity a) { super(a); }
    @Override String name() { return "Status"; }
    @Override View make() { return list(); }

    @Override void tools(LinearLayout bar) {
        toggle = Ui.tool(bar, "Enable link", v -> toggle());
        test = Ui.tool(bar, "Test internet", v -> checkInternet());
    }

    private void toggle() {
        SharedPreferences prefs = Settings.get(a);
        if (prefs.getBoolean(Settings.ENABLED, false)) {
            if (!prefs.edit().putBoolean(Settings.ENABLED, false).commit()) a.note(this, "Could not disable the link.");
        } else {
            try {
                String host = SettingsPage.normalizeHost(prefs.getString(Settings.HOST, ""));
                String ports = SettingsPage.normalizePorts(prefs.getString(Settings.PORTS, SettingsPage.DEFAULT_PORTS));
                if (!prefs.edit().putString(Settings.HOST, host).putString(Settings.PORTS, ports)
                        .putBoolean(Settings.ENABLED, true).commit()) {
                    a.note(this, "Could not enable the link.");
                    return;
                }
                new Thread(() -> MainActivity.command("service", "start", "yawl.aa.tunnel/internet"), "yawl-enable").start();
            } catch (IllegalArgumentException error) {
                a.note(this, "Check the IPv4 address and projection ports in Settings.");
                return;
            }
        }
        testResult = "";
        refresh();
    }

    @Override void refresh() {
        boolean enabled = Settings.get(a).getBoolean(Settings.ENABLED, false);
        Map<String, String> snapshot = readState();
        connected = enabled && "1".equals(snapshot.get("connected"));
        String status = enabled ? value(snapshot, "status", "Starting root service") : "Internet link off";
        if (enabled && "Internet link off".equals(status)) status = "Starting root service";
        String detail = enabled ? value(snapshot, "detail", "Waiting for NEMESIS service status. See Logs.")
                : "Enable the link to share the phone's cellular internet.";
        toggle.setText(enabled ? "Disable link" : "Enable link");
        toggle.look(enabled ? Btn.PLAIN : Btn.MAIN);
        test.usable(connected && !testing);
        test.setText(testing ? "Checking…" : "Test internet");

        List<Row> out = new ArrayList<Row>();
        out.add(Row.tall(status, detail).value(connected ? "Connected" : enabled ? "Waiting" : "Off",
                connected ? R.color.good : 0));
        if (testing || !testResult.isEmpty())
            out.add(Row.tall("Internet test", testing ? "Checking DNS and HTTP…" : testResult)
                    .value(testing ? "" : testColor == R.color.good ? "Passed" : "Failed", testColor));
        out.add(Row.tall("Head unit Wi-Fi", "").value(value(snapshot, "local", "—"), 0));
        out.add(Row.tall("Phone Wi-Fi", "").value(value(snapshot, "phone", "—"), 0));
        out.add(Row.tall("Projection interface", "").value(value(snapshot, "interface", "—"), 0));
        out.add(Row.tall("Tunnel traffic", "Sent " + bytes(number(snapshot.get("sent"))) + "  •  Received "
                + bytes(number(snapshot.get("received")))));
        rows.show(out);
    }

    private void checkInternet() {
        if (!connected || testing) return;
        testing = true;
        refresh();
        new Thread(() -> {
            String result;
            boolean passed = false;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL("http://connectivitycheck.gstatic.com/generate_204").openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setInstanceFollowRedirects(false);
                int code = connection.getResponseCode();
                passed = code == 204;
                result = passed ? "DNS and internet request succeeded." : "Internet endpoint returned HTTP " + code + ".";
            } catch (Exception e) {
                result = "Internet check failed: " + e.getMessage();
                android.util.Log.w("YawlAATunnel", "Connectivity test", e);
            } finally {
                if (connection != null) connection.disconnect();
            }
            final String message = result;
            final boolean success = passed;
            handler.post(() -> {
                testing = false;
                testResult = message;
                testColor = success ? R.color.good : R.color.risk;
                refresh();
            });
        }, "yawl-aa-tunnel-test").start();
    }

    private static String bytes(long value) {
        if (value < 1024) return value + " B";
        if (value < 1024 * 1024) return String.format(Locale.US, "%.1f KiB", value / 1024.0);
        return String.format(Locale.US, "%.1f MiB", value / (1024.0 * 1024));
    }

    private static Map<String, String> readState() {
        Map<String, String> result = new HashMap<String, String>();
        File state = new File(MainActivity.BASE + "/runtime/status.txt");
        if (System.currentTimeMillis() - state.lastModified() > 35000) return result;
        try (BufferedReader reader = new BufferedReader(new FileReader(state))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int equal = line.indexOf('=');
                if (equal > 0) result.put(line.substring(0, equal), line.substring(equal + 1));
            }
        } catch (Exception ignored) {}
        return result;
    }

    private static String value(Map<String, String> map, String key, String fallback) {
        String text = map.get(key);
        return text == null || text.isEmpty() ? fallback : text;
    }

    private static long number(String value) {
        try { return Long.parseLong(value); } catch (Exception ignored) { return 0; }
    }
}
