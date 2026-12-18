package com.nemesis.internet.phone;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.nemesis.internet.Routes;
import com.nemesis.internet.Settings;
import com.nemesis.internet.Ui;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private Ui ui;
    private TextView status, detail, address, peer;
    private EditText override;
    private Button start, stop;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 750);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.bg);
        root.addView(ui.header("Internet companion"));
        ScrollView scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(24));
        scroll.addView(content);

        LinearLayout state = ui.panel("LINK STATUS");
        status = ui.text("Relay off", 25, ui.ink, true);
        detail = ui.text("", 16, ui.sub, false);
        state.addView(status); ui.gap(state, 8); state.addView(detail);
        ui.gap(state, 18);
        start = ui.button("Start relay", true);
        stop = ui.button("Stop", false);
        ui.actions(state, start, stop);
        ui.gap(state, 10);
        Button background = ui.button("Background settings", false);
        state.addView(background);
        ui.gap(state, 8);
        state.addView(ui.text("The relay remains enabled after closing this screen. On phones with strict battery management, allow background battery use in app settings.", 14, ui.sub, false));
        content.addView(state); ui.gap(content, 16);

        LinearLayout pairing = ui.panel("WI-FI LINK");
        pairing.addView(ui.text("Phone Wi-Fi address", 15, ui.sub, false));
        address = ui.text("Waiting for Wi-Fi", 22, ui.ink, true);
        address.setTextIsSelectable(true);
        pairing.addView(address); ui.gap(pairing, 16);
        pairing.addView(ui.text("Allowed head unit", 15, ui.sub, false));
        peer = ui.text("Auto-detecting", 22, ui.ink, true);
        pairing.addView(peer); ui.gap(pairing, 12);
        pairing.addView(ui.text("Head unit IP override (optional)", 15, ui.sub, false));
        ui.gap(pairing, 6);
        override = ui.field("Auto-detect access point", Settings.get(this).getString(Settings.PEER, ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        pairing.addView(override);
        ui.gap(pairing, 12);
        pairing.addView(ui.text("Connect wireless Android Auto and start the relay. The head unit connects automatically over the car's Wi-Fi. Your phone's other apps continue using their usual connection.", 15, ui.sub, false));
        content.addView(pairing);
        setContentView(root);

        start.setOnClickListener(v -> {
            String value = override.getText().toString().trim();
            if (!value.isEmpty()) {
                try { value = Routes.format(Routes.parse(value)); }
                catch (IllegalArgumentException e) { Toast.makeText(this, "Enter a valid head unit IPv4 address", Toast.LENGTH_LONG).show(); return; }
            }
            Settings.get(this).edit().putString(Settings.PEER, value).putBoolean(Settings.ENABLED, true).apply();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
            RelayService.start(this);
            update();
        });
        stop.setOnClickListener(v -> RelayService.stop(this));
        background.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()))));
        if (Settings.get(this).getBoolean(Settings.ENABLED, false) && !RelayService.running) RelayService.start(this);
        update();
    }

    private void update() {
        Ui.updateText(status, RelayService.status);
        status.setTextColor(RelayService.connected ? ui.good : ui.ink);
        Ui.updateText(detail, RelayService.detail);
        Ui.updateText(address, RelayService.wifiIp.isEmpty() ? "Waiting for Wi-Fi" : RelayService.wifiIp);
        Ui.updateText(peer, RelayService.headUnitIp.isEmpty() ? "Auto-detecting" : RelayService.headUnitIp);
        start.setEnabled(!RelayService.running);
        stop.setEnabled(RelayService.running);
        override.setEnabled(!RelayService.running);
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
