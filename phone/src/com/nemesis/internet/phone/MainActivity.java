package com.nemesis.internet.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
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
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private Ui ui;
    private TextView status, detail, address, peer;
    private EditText override;
    private Button start, stop, autoCar;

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
        start = ui.button("Enable automatic relay", true);
        stop = ui.button("Disable", false);
        ui.actions(state, start, stop);
        ui.gap(state, 10);
        autoCar = ui.button("Automatic startup device", false);
        state.addView(autoCar); ui.gap(state, 8);
        Button background = ui.button("Background settings", false);
        state.addView(background);
        ui.gap(state, 8);
        state.addView(ui.text("The enabled relay wakes when a paired Bluetooth device connects or the car's Wi-Fi becomes available. For strict battery management, allow background battery use.", 14, ui.sub, false));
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
        pairing.addView(ui.text("Enable the relay once. Wireless Android Auto starts the local link whenever the car is ready. Your phone's other apps continue using their usual connection.", 15, ui.sub, false));
        content.addView(pairing);
        ui.gap(content, 16);
        LinearLayout diagnostics = ui.panel("DIAGNOSTICS");
        Button viewLog = ui.button("View logs", false);
        Button exportLog = ui.button("Export logs", false);
        ui.actions(diagnostics, viewLog, exportLog);
        ui.gap(diagnostics, 8);
        diagnostics.addView(ui.text("Logs include Wi-Fi discovery, connection attempts, cellular availability and relay failures.", 15, ui.sub, false));
        content.addView(diagnostics);
        setContentView(root);

        start.setOnClickListener(v -> {
            String value = override.getText().toString().trim();
            if (!value.isEmpty()) {
                try { value = Routes.format(Routes.parse(value)); }
                catch (IllegalArgumentException e) { Toast.makeText(this, "Enter a valid head unit IPv4 address", Toast.LENGTH_LONG).show(); return; }
            }
            Settings.get(this).edit().putString(Settings.PEER, value).putBoolean(Settings.ENABLED, true).apply();
            requestStartupPermissions();
            RelayService.start(this);
            update();
        });
        stop.setOnClickListener(v -> RelayService.stop(this));
        autoCar.setOnClickListener(v -> {
            if (!bluetoothAllowed()) requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, 3);
            else chooseAutoCar();
        });
        background.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()))));
        viewLog.setOnClickListener(v -> showLogs());
        exportLog.setOnClickListener(v -> {
            Intent document = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            document.addCategory(Intent.CATEGORY_OPENABLE);
            document.setType("text/plain");
            document.putExtra(Intent.EXTRA_TITLE, "Nemesis-Internet-Phone.log");
            startActivityForResult(document, 2);
        });
        if (Settings.get(this).getBoolean(Settings.ENABLED, false)) {
            if (!RelayService.running) RelayService.start(this);
            if (!Settings.get(this).getBoolean("startup_permissions_prompted", false)) requestStartupPermissions();
        }
        update();
    }

    private boolean bluetoothAllowed() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStartupPermissions() {
        List<String> permissions = new ArrayList<>();
        if (!bluetoothAllowed()) permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        Settings.get(this).edit().putBoolean("startup_permissions_prompted", true).apply();
        if (!permissions.isEmpty()) requestPermissions(permissions.toArray(new String[0]), 1);
    }

    private void chooseAutoCar() {
        List<String> names = new ArrayList<>(), addresses = new ArrayList<>();
        names.add("Any paired Bluetooth device"); addresses.add("");
        try {
            BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter != null) for (BluetoothDevice device : adapter.getBondedDevices()) {
                String name = device.getName();
                names.add(name == null ? device.getAddress() : name);
                addresses.add(device.getAddress());
            }
        } catch (RuntimeException e) { Diagnostics.log(this, "Could not enumerate paired devices: " + e); }
        int selected = Math.max(0, addresses.indexOf(Settings.get(this).getString(Settings.AUTO_CAR, "")));
        new AlertDialog.Builder(this).setTitle("Wake relay when this device connects")
                .setSingleChoiceItems(names.toArray(new String[0]), selected, (dialog, which) -> {
                    Settings.get(this).edit().putString(Settings.AUTO_CAR, addresses.get(which)).apply();
                    dialog.dismiss(); update();
                }).setNegativeButton("Cancel", null).show();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 3 && bluetoothAllowed()) chooseAutoCar();
        update();
    }

    private void update() {
        Ui.updateText(status, RelayService.status);
        status.setTextColor(RelayService.connected ? ui.good : ui.ink);
        Ui.updateText(detail, RelayService.detail);
        Ui.updateText(address, RelayService.wifiIp.isEmpty() ? "Waiting for Wi-Fi" : RelayService.wifiIp);
        Ui.updateText(peer, RelayService.headUnitIp.isEmpty() ? "Auto-detecting" : RelayService.headUnitIp);
        boolean enabled = Settings.get(this).getBoolean(Settings.ENABLED, false);
        start.setText(enabled ? "Restart relay" : "Enable automatic relay");
        start.setEnabled(!RelayService.running);
        stop.setEnabled(enabled || RelayService.running);
        autoCar.setText(bluetoothAllowed() ? "Automatic startup device" : "Allow Bluetooth automatic startup");
        override.setEnabled(!RelayService.running);
    }

    private void showLogs() {
        String contents = Diagnostics.read(this);
        TextView text = ui.text(contents.isEmpty() ? "No relay log entries yet." : contents, 13, ui.ink, false);
        text.setTextIsSelectable(true);
        text.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(10));
        ScrollView scroll = new ScrollView(this); scroll.addView(text);
        new AlertDialog.Builder(this).setTitle("Relay log").setView(scroll).setPositiveButton("Close", null).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 2 || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            String message;
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("Document unavailable");
                Diagnostics.export(this, out);
                message = "Relay log saved";
            } catch (Exception e) { message = "Export failed: " + e.getMessage(); }
            String resultText = message;
            handler.post(() -> Toast.makeText(this, resultText, Toast.LENGTH_LONG).show());
        }, "nemesis-log-export").start();
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
