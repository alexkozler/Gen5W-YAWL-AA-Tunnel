package com.nemesis.internet.hu;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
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
import java.util.Locale;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private Ui ui;
    private TextView status, detail, usage, testResult;
    private EditText host, ports;
    private CheckBox requireAa;
    private Button start, stop, test;
    private boolean testing;

    private final Runnable refresh = new Runnable() {
        @Override public void run() { update(); handler.postDelayed(this, 1000); }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.bg);
        root.addView(ui.header("Internet link"));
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
        state.addView(usage); ui.gap(state, 14);
        start = ui.button("Enable link", true);
        stop = ui.button("Stop", false);
        ui.actions(state, start, stop); ui.gap(state, 10);
        test = ui.button("Test internet", false);
        state.addView(test);
        testResult = ui.text("", 15, ui.sub, false);
        state.addView(testResult);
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
        ports = ui.field(Peers.DEFAULT_PORTS, Settings.get(this).getString(Settings.PORTS, Peers.DEFAULT_PORTS), InputType.TYPE_CLASS_TEXT);
        config.addView(ports); ui.gap(config, 12);
        config.addView(ui.text("Connect wireless Android Auto and start the Internet companion on your phone. Enable once; the background service reconnects when the car and phone are linked.", 15, ui.sub, false));
        addPanel(content, config, wide, false);
        setContentView(root);
        root.setFocusableInTouchMode(true); root.requestFocus();
        start.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { enable(); } });
        stop.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { InternetService.stop(MainActivity.this); } });
        test.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View view) { checkInternet(); } });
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
            Peers.parsePorts(portText);
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, "Check the IPv4 address and projection ports.", Toast.LENGTH_LONG).show();
            return;
        }
        Settings.get(this).edit().putString(Settings.HOST, ip).putString(Settings.PORTS, portText)
                .putBoolean(Settings.REQUIRE_AA, requireAa.isChecked()).apply();
        Intent permission = VpnService.prepare(this);
        if (permission != null) startActivityForResult(permission, 1);
        else startLink();
    }

    private void startLink() {
        Settings.get(this).edit().putBoolean(Settings.ENABLED, true).commit();
        InternetService.start(this);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 1 && result == RESULT_OK) startLink();
        else if (request == 1) Toast.makeText(this, "VPN permission is required to route HU app traffic.", Toast.LENGTH_LONG).show();
    }

    private void checkInternet() {
        if (!InternetService.connected || testing) return;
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
                } catch (Exception e) { result = "Internet check failed. See the phone relay or Android Auto link."; }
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
        boolean running = InternetService.running;
        Ui.updateText(status, running ? InternetService.status : armed ? "Waiting for Android Auto" : "Internet link off");
        status.setTextColor(InternetService.connected ? ui.good : ui.ink);
        Ui.updateText(detail, running ? InternetService.detail : armed
                ? "The background service will start the internet link when wireless projection connects."
                : "Enable the link when wireless Android Auto is connected.");
        Ui.updateText(usage, "Sent " + bytes(InternetService.uploaded.get()) + "   Received " + bytes(InternetService.downloaded.get()));
        start.setEnabled(!armed && !running); stop.setEnabled(armed || running);
        host.setEnabled(!armed && !running); ports.setEnabled(!armed && !running); requireAa.setEnabled(!armed && !running);
        test.setEnabled(InternetService.connected && !testing);
    }
    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
