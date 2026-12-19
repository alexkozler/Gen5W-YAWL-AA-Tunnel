package com.yawl.aatunnel.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.text.InputType;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.yawl.aatunnel.Routes;
import com.yawl.aatunnel.Settings;
import com.yawl.aatunnel.Ui;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private Ui ui;
    private TextView status, detail, address, peer, setupStatus;
    private EditText override;
    private Button start, stop, autoCar, background;
    private boolean setupInProgress, batteryForSetup, associationUiLaunched;
    private static final int STARTUP_PERMISSIONS = 1, EXPORT_LOG = 2, BATTERY_REQUEST = 3, ASSOCIATION_REQUEST = 4, UNUSED_REQUEST = 5;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 750);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            setupInProgress = savedInstanceState.getBoolean("setupInProgress");
            batteryForSetup = savedInstanceState.getBoolean("batteryForSetup");
            associationUiLaunched = savedInstanceState.getBoolean("associationUiLaunched");
        }
        ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.bg);
        root.addView(ui.header("AA Tunnel"));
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
        start = ui.button("Set up auto-connect", true);
        stop = ui.button("Disable", false);
        ui.actions(state, start, stop);
        ui.gap(state, 10);
        autoCar = ui.button("Automatic startup device", false);
        state.addView(autoCar); ui.gap(state, 8);
        background = ui.button("Battery optimization", false);
        state.addView(background);
        ui.gap(state, 8);
        setupStatus = ui.text("", 14, ui.sub, false);
        state.addView(setupStatus);
        ui.gap(state, 8);
        state.addView(ui.text("Link your car once for automatic startup. The foreground relay ends when the Android Auto tunnel closes.", 14, ui.sub, false));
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
            if (!saveOverride()) return;
            if (!Settings.get(this).getBoolean(Settings.SETUP_COMPLETE, false)
                    || !Settings.get(this).getBoolean(Settings.ENABLED, false)) beginSetup();
            else RelayService.start(this, "Manual connection");
            update();
        });
        stop.setOnClickListener(v -> { setupInProgress = false; RelayService.stop(this); update(); });
        autoCar.setOnClickListener(v -> beginSetup());
        background.setOnClickListener(v -> requestBatteryExemption(false));
        viewLog.setOnClickListener(v -> showLogs());
        exportLog.setOnClickListener(v -> {
            Intent document = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            document.addCategory(Intent.CATEGORY_OPENABLE);
            document.setType("text/plain");
            document.putExtra(Intent.EXTRA_TITLE, "YAWL-AA-Tunnel-Phone.log");
            startActivityForResult(document, EXPORT_LOG);
        });
        if (!Settings.get(this).getBoolean(Settings.SETUP_COMPLETE, false) && !setupInProgress) {
            handler.post(this::beginSetup);
        } else if (Settings.get(this).getBoolean(Settings.ENABLED, false) && !setupInProgress) {
            if (PresenceSetup.restore(this)) {
                RelayService.waitingStatus("Automatic relay enabled", "Waiting for the car to connect.", "", "");
            } else if (!RelayService.running) {
                RelayService.waitingStatus("Automatic relay enabled", "Waiting for the next Bluetooth connection.", "", "");
            }
        }
        update();
    }

    private boolean bluetoothAllowed() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean saveOverride() {
        String value = override.getText().toString().trim();
        if (!value.isEmpty()) {
            try { value = Routes.format(Routes.parse(value)); }
            catch (IllegalArgumentException e) {
                Toast.makeText(this, "Enter a valid head unit IPv4 address", Toast.LENGTH_LONG).show();
                return false;
            }
        }
        Settings.get(this).edit().putString(Settings.PEER, value).apply();
        return true;
    }

    private void beginSetup() {
        if (setupInProgress || isFinishing()) return;
        if (!saveOverride()) return;
        setupInProgress = true;
        List<String> permissions = new ArrayList<>();
        if (!bluetoothAllowed()) permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!permissions.isEmpty()) requestPermissions(permissions.toArray(new String[0]), STARTUP_PERMISSIONS);
        else requestBatteryExemption(true);
        update();
    }

    private boolean batteryUnrestricted() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        return power != null && power.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestBatteryExemption(boolean continuingSetup) {
        if (batteryUnrestricted()) {
            if (continuingSetup) requestUnusedAppExemption();
            return;
        }
        batteryForSetup = continuingSetup;
        try {
            Intent request = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(request, BATTERY_REQUEST);
        } catch (RuntimeException e) {
            Diagnostics.log(this, "Battery exemption prompt unavailable: " + e);
            if (continuingSetup) requestUnusedAppExemption();
            else startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    private void requestUnusedAppExemption() {
        if (!setupInProgress || isFinishing()) return;
        if (Build.VERSION.SDK_INT < 30 || getPackageManager().isAutoRevokeWhitelisted()) {
            chooseAutoCar();
            return;
        }
        String setting = Build.VERSION.SDK_INT >= 33 ? "Pause app activity if unused"
                : Build.VERSION.SDK_INT >= 31 ? "Remove permissions and free up space" : "Remove permissions if app isn't used";
        new AlertDialog.Builder(this).setTitle("Keep automatic startup available")
                .setMessage("To keep the relay ready after months of inactivity, turn off “" + setting + "” in Android's app settings.")
                .setPositiveButton("Open settings", (dialog, which) -> {
                    String action = Build.VERSION.SDK_INT >= 31 ? android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                            : Intent.ACTION_AUTO_REVOKE_PERMISSIONS;
                    try { startActivityForResult(new Intent(action, Uri.parse("package:" + getPackageName())), UNUSED_REQUEST); }
                    catch (RuntimeException e) {
                        Diagnostics.log(this, "Unused app settings unavailable: " + e);
                        chooseAutoCar();
                    }
                }).setNegativeButton("Continue", (dialog, which) -> chooseAutoCar())
                .setOnCancelListener(dialog -> chooseAutoCar()).show();
    }

    private void chooseAutoCar() {
        if (!setupInProgress || isFinishing()) return;
        List<String> names = new ArrayList<>(), addresses = new ArrayList<>();
        if (bluetoothAllowed()) {
            try {
                BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                if (adapter != null) for (BluetoothDevice device : adapter.getBondedDevices()) {
                    String name = device.getName();
                    names.add(name == null ? device.getAddress() : name);
                    addresses.add(device.getAddress());
                }
            } catch (RuntimeException e) { Diagnostics.log(this, "Could not enumerate paired devices: " + e); }
        }
        names.add("Any paired device (Bluetooth fallback)"); addresses.add("");
        String current = Settings.get(this).getString(Settings.AUTO_CAR, "");
        int selected = current.isEmpty() && addresses.size() > 1 ? -1 : addresses.indexOf(current);
        String title = PresenceSetup.supported(this) ? "Link your car for automatic startup" : "Wake relay when this device connects";
        new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(names.toArray(new String[0]), selected, (dialog, which) -> {
                    dialog.dismiss(); selectCar(addresses.get(which));
                }).setNegativeButton("Later", (dialog, which) -> cancelSetup())
                .setOnCancelListener(dialog -> cancelSetup()).show();
    }

    private void selectCar(String address) {
        PresenceSetup.stop(this);
        Settings.get(this).edit().putString(Settings.AUTO_CAR, address)
                .putBoolean(Settings.AUTO_CAR_CONNECTED, false).apply();
        if (address.isEmpty() || !PresenceSetup.supported(this) || PresenceSetup.associated(this, address)) {
            finishSetup(); return;
        }
        CompanionDeviceManager manager = getSystemService(CompanionDeviceManager.class);
        AssociationRequest request = new AssociationRequest.Builder().setSingleDevice(true)
                .addDeviceFilter(new BluetoothDeviceFilter.Builder().setAddress(address).build()).build();
        associationUiLaunched = false;
        try {
            if (Build.VERSION.SDK_INT >= 33) associateModern(manager, request);
            else manager.associate(request, new CompanionDeviceManager.Callback() {
                @Override public void onDeviceFound(IntentSender sender) { showAssociation(sender); }
                @Override public void onFailure(CharSequence error) { associationFailed(error); }
            }, handler);
        } catch (RuntimeException e) { associationFailed(e.toString()); }
    }

    private void associateModern(CompanionDeviceManager manager, AssociationRequest request) {
        manager.associate(request, getMainExecutor(), new CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(IntentSender sender) { showAssociation(sender); }
            @Override public void onAssociationCreated(AssociationInfo association) {
                if (association.getDeviceMacAddress() != null && association.getDeviceMacAddress().toString()
                        .equalsIgnoreCase(Settings.get(MainActivity.this).getString(Settings.AUTO_CAR, ""))) finishSetup();
            }
            @Override public void onFailure(CharSequence error) { associationFailed(error); }
        });
    }

    private void showAssociation(IntentSender sender) {
        if (!setupInProgress || associationUiLaunched || isFinishing()) return;
        try {
            associationUiLaunched = true;
            startIntentSenderForResult(sender, ASSOCIATION_REQUEST, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException e) { associationFailed(e.toString()); }
    }

    private void associationFailed(CharSequence error) {
        if (!setupInProgress) return;
        Diagnostics.log(this, "Car association not established: " + error);
        Toast.makeText(this, "Using Bluetooth startup fallback. You can link your car later.", Toast.LENGTH_LONG).show();
        finishSetup();
    }

    private void finishSetup() {
        if (!setupInProgress) return;
        setupInProgress = false;
        associationUiLaunched = false;
        Settings.get(this).edit().putBoolean(Settings.SETUP_COMPLETE, true)
                .putBoolean(Settings.ENABLED, true).commit();
        if (PresenceSetup.restore(this)) {
            RelayService.endIdleFallback(this);
            RelayService.waitingStatus("Automatic relay enabled", "Waiting for the car to connect.", "", "");
        } else {
            RelayService.start(this, "Automatic relay configured");
        }
        update();
    }

    private void cancelSetup() {
        setupInProgress = false;
        update();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == STARTUP_PERMISSIONS && setupInProgress) requestBatteryExemption(true);
        update();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("setupInProgress", setupInProgress);
        state.putBoolean("batteryForSetup", batteryForSetup);
        state.putBoolean("associationUiLaunched", associationUiLaunched);
        super.onSaveInstanceState(state);
    }

    private void update() {
        Ui.updateText(status, RelayService.status);
        status.setTextColor(RelayService.connected ? ui.good : ui.ink);
        Ui.updateText(detail, RelayService.detail);
        Ui.updateText(address, RelayService.wifiIp.isEmpty() ? "Waiting for Wi-Fi" : RelayService.wifiIp);
        Ui.updateText(peer, RelayService.headUnitIp.isEmpty() ? "Auto-detecting" : RelayService.headUnitIp);
        boolean enabled = Settings.get(this).getBoolean(Settings.ENABLED, false);
        boolean configured = Settings.get(this).getBoolean(Settings.SETUP_COMPLETE, false);
        start.setText(!configured || !enabled ? "Set up auto-connect" : "Connect now");
        start.setEnabled(!setupInProgress && (!RelayService.running || !configured));
        stop.setEnabled(enabled || RelayService.running);
        autoCar.setEnabled(!setupInProgress);
        autoCar.setText(bluetoothAllowed() ? "Automatic startup device" : "Allow Bluetooth automatic startup");
        boolean unrestricted = batteryUnrestricted();
        background.setText(unrestricted ? "Battery optimization off" : "Allow unrestricted battery use");
        background.setEnabled(!unrestricted && !setupInProgress);
        String presence = Settings.get(this).getBoolean(Settings.PRESENCE_READY, false)
                ? "Car linked for automatic startup" : "Bluetooth startup fallback";
        setupStatus.setText((configured ? presence : "Setup required") + " • "
                + (bluetoothAllowed() ? "Nearby devices allowed" : "Nearby devices needed") + " • "
                + (unrestricted ? "Battery unrestricted" : "Battery optimization on"));
        override.setEnabled(!RelayService.running && !setupInProgress);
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
        if (request == BATTERY_REQUEST) {
            if (batteryForSetup) { batteryForSetup = false; requestUnusedAppExemption(); }
            update(); return;
        }
        if (request == UNUSED_REQUEST) {
            chooseAutoCar();
            return;
        }
        if (request == ASSOCIATION_REQUEST) {
            associationUiLaunched = false;
            if (setupInProgress) {
                if (result == RESULT_OK || PresenceSetup.associated(this, Settings.get(this).getString(Settings.AUTO_CAR, ""))) finishSetup();
                else associationFailed("User closed the association dialog");
            }
            return;
        }
        if (request != EXPORT_LOG || result != RESULT_OK || data == null || data.getData() == null) return;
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
        }, "yawl-log-export").start();
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
