package com.nemesis.internet.hu;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.nemesis.internet.Routes;
import com.nemesis.internet.Settings;
import com.nemesis.internet.Ui;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final String BASE = "/data/nemesis/apps/nemesis.internet";
    private static final String LOG = "/data/nemesis/logs/nemesis.internet/internet.log";
    private static final String DEFAULT_PORTS = "40515, 5277";
    private final Handler handler = new Handler();
    private Ui ui;
    private TextView status, detail, usage, testResult, addresses, reportResult;
    private EditText host, ports;
    private CheckBox requireAa;
    private Button start, stop, test;
    private boolean testing;
    private boolean connected;

    private final Runnable refresh = new Runnable() {
        @Override public void run() { update(); handler.postDelayed(this, 1000); }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.bg);
        root.addView(ui.compactHeader("NEMESIS Internet - AA Tunnel"));
        ScrollView scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = new LinearLayout(this);
        boolean wide = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density >= 680;
        content.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16));
        scroll.addView(content);

        LinearLayout state = ui.panel("LINK STATUS");
        status = ui.text("Internet link off", 26, ui.ink, true);
        detail = ui.text("", 16, ui.sub, false);
        state.addView(status); ui.gap(state, 8); state.addView(detail); ui.gap(state, 16);
        usage = ui.text("Sent 0 B   Received 0 B", 17, ui.ink, false);
        state.addView(usage); ui.gap(state, 8);
        addresses = ui.text("HU —   Phone —", 15, ui.sub, false);
        state.addView(addresses); ui.gap(state, 14);
        start = ui.button("Enable link", true);
        stop = ui.button("Stop", false);
        ui.actions(state, start, stop); ui.gap(state, 10);
        test = ui.button("Test internet", false);
        state.addView(test);
        testResult = ui.text("", 15, ui.sub, false);
        state.addView(testResult);
        ui.gap(state, 12);
        Button viewLog = ui.button("View logs", false);
        Button export = ui.button("Export to USB", false);
        ui.actions(state, viewLog, export);
        reportResult = ui.text("", 15, ui.sub, false);
        state.addView(reportResult);
        addPanel(content, state, wide, true);

        LinearLayout config = ui.panel("LINK SETTINGS");
        config.addView(ui.text("Phone Wi-Fi address (optional)", 15, ui.sub, false));
        ui.gap(config, 6);
        host = ui.field("Auto-detect phone", Settings.get(this).getString(Settings.HOST, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        config.addView(host); ui.gap(config, 14);
        requireAa = new CheckBox(this);
        requireAa.setText("Only while wireless Android Auto is active");
        requireAa.setTextSize(17); requireAa.setTextColor(ui.ink);
        requireAa.setChecked(Settings.get(this).getBoolean(Settings.REQUIRE_AA, true));
        config.addView(requireAa); ui.gap(config, 10);
        config.addView(ui.text("Projection TCP ports", 15, ui.sub, false));
        ui.gap(config, 6);
        ports = ui.field(DEFAULT_PORTS, Settings.get(this).getString(Settings.PORTS, DEFAULT_PORTS), InputType.TYPE_CLASS_TEXT);
        config.addView(ports); ui.gap(config, 12);
        config.addView(ui.text("Connect wireless Android Auto and start the Internet companion on your phone. The NEMESIS root service detects the phone and starts its own temporary tunnel.", 15, ui.sub, false));
        addPanel(content, config, wide, false);
        setContentView(root);
        root.setFocusableInTouchMode(true); root.requestFocus();
        start.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { enable(); } });
        stop.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) {
            Settings.get(MainActivity.this).edit().putBoolean(Settings.ENABLED, false).commit();
            update();
        } });
        test.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { checkInternet(); } });
        viewLog.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { showLogs(); } });
        export.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { exportReport(); } });
        update();
    }

    private void addPanel(LinearLayout parent, LinearLayout panel, boolean wide, boolean first) {
        LinearLayout.LayoutParams params = wide ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2);
        if (first) { if (wide) params.rightMargin = ui.dp(12); else params.bottomMargin = ui.dp(12); }
        parent.addView(panel, params);
    }

    private void enable() {
        String ip = host.getText().toString().trim();
        String portText = ports.getText().toString().trim();
        try {
            if (!ip.isEmpty()) ip = Routes.format(Routes.parse(ip));
            String[] values = portText.split("[,\\s]+");
            if (values.length == 0 || values.length > 8) throw new IllegalArgumentException();
            StringBuilder normalized = new StringBuilder();
            for (String value : values) {
                int port = Integer.parseInt(value);
                if (port < 1 || port > 65535) throw new IllegalArgumentException();
                if (normalized.length() > 0) normalized.append(", ");
                normalized.append(port);
            }
            portText = normalized.toString();
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, "Check the IPv4 address and projection ports.", Toast.LENGTH_LONG).show();
            return;
        }
        Settings.get(this).edit().putString(Settings.HOST, ip).putString(Settings.PORTS, portText)
                .putBoolean(Settings.REQUIRE_AA, requireAa.isChecked()).putBoolean(Settings.ENABLED, true).commit();
        // If the package's watcher was stopped from Manager, re-arm it explicitly.
        new Thread(new Runnable() { @Override public void run() {
            command("service", "start", "nemesis.internet/internet");
        } }, "nemesis-enable").start();
        update();
    }

    private void checkInternet() {
        if (!connected || testing) return;
        testing = true;
        testResult.setText("Checking DNS and HTTP…");
        new Thread(new Runnable() {
            @Override public void run() {
                String result;
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) new URL("http://connectivitycheck.gstatic.com/generate_204").openConnection();
                    connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
                    connection.setInstanceFollowRedirects(false);
                    int code = connection.getResponseCode();
                    result = code == 204 ? "DNS and internet request succeeded." : "Internet endpoint returned HTTP " + code + ".";
                } catch (Exception e) { result = "Internet check failed: " + e.getMessage(); android.util.Log.w("NemesisInternet", "Connectivity test", e); }
                finally { if (connection != null) connection.disconnect(); }
                final String message = result;
                handler.post(new Runnable() { @Override public void run() { testing = false; testResult.setText(message); update(); } });
            }
        }, "nemesis-internet-test").start();
    }

    private String bytes(long value) {
        if (value < 1024) return value + " B";
        if (value < 1024 * 1024) return String.format(Locale.US, "%.1f KiB", value / 1024.0);
        return String.format(Locale.US, "%.1f MiB", value / (1024.0 * 1024));
    }

    private void update() {
        boolean armed = Settings.get(this).getBoolean(Settings.ENABLED, false);
        Map<String, String> snapshot = readState();
        connected = armed && "1".equals(snapshot.get("connected"));
        String title = armed ? value(snapshot, "status", "Starting root service") : "Internet link off";
        if (armed && "Internet link off".equals(title)) title = "Starting root service";
        Ui.updateText(status, title);
        status.setTextColor(connected ? ui.good : ui.ink);
        Ui.updateText(detail, armed ? value(snapshot, "detail", "Waiting for NEMESIS service status. View or export the logs for details.")
                : "Enable the link when wireless Android Auto is connected.");
        Ui.updateText(addresses, "HU " + value(snapshot, "local", "—") + "  •  Phone " + value(snapshot, "phone", "—")
                + "  •  " + value(snapshot, "interface", "—"));
        Ui.updateText(usage, "Sent " + bytes(number(snapshot.get("sent"))) + "   Received " + bytes(number(snapshot.get("received"))));
        start.setEnabled(!armed); stop.setEnabled(armed);
        host.setEnabled(!armed); ports.setEnabled(!armed); requireAa.setEnabled(!armed);
        test.setEnabled(connected && !testing);
    }

    private Map<String, String> readState() {
        Map<String, String> result = new HashMap<String, String>();
        File state = new File(BASE + "/runtime/status.txt");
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

    private static String command(String... args) {
        try {
            String[] cmd = new String[args.length + 1];
            cmd[0] = "/system/xbin/nemesis";
            System.arraycopy(args, 0, cmd, 1, args.length);
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] data = new byte[4096]; int n;
            while ((n = in.read(data)) > 0) out.write(data, 0, n);
            in.close(); int rc = p.waitFor();
            return (rc == 0 ? "" : "Exit " + rc + ": ") + out.toString("UTF-8").trim();
        } catch (Exception e) { return "Could not run NEMESIS: " + e.getMessage(); }
    }

    private void showLogs() {
        String text;
        try (RandomAccessFile file = new RandomAccessFile(LOG, "r")) {
            long offset = Math.max(0, file.length() - 48000);
            file.seek(offset);
            byte[] data = new byte[(int)(file.length() - offset)];
            file.readFully(data);
            text = new String(data, "UTF-8");
        } catch (Exception e) { text = "Service log unavailable: " + e.getMessage(); }
        TextView log = ui.text(text.isEmpty() ? "No service log entries yet." : text, 13, ui.ink, false);
        log.setTextIsSelectable(true); log.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        ScrollView scroll = new ScrollView(this); scroll.addView(log);
        new AlertDialog.Builder(this).setTitle("Internet service log").setView(scroll).setPositiveButton("Close", null).show();
    }

    private void exportReport() {
        reportResult.setText("Writing diagnostic report to USB…");
        new Thread(new Runnable() { @Override public void run() {
            final String result = command("root", "-c", "/system/bin/sh " + BASE + "/scripts/export.sh");
            handler.post(new Runnable() { @Override public void run() { reportResult.setText(result); } });
        } }, "nemesis-export").start();
    }
    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
