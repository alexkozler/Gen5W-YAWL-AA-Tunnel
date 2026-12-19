package com.yawl.aatunnel.phone;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.yawl.aatunnel.Settings;

/** Bluetooth broadcasts are the fallback when system-managed companion presence is unavailable. */
public final class CarConnectedReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Settings.get(context).getBoolean(Settings.ENABLED, false)) return;
        String action = intent.getAction();
        boolean connected = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
        boolean disconnected = BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action);
        boolean profile = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action);
        if (!connected && !disconnected && (!profile || intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED)) return;
        try {
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null || (!disconnected && device.getBondState() != BluetoothDevice.BOND_BONDED)) return;
            String address = device.getAddress();
            String chosen = Settings.get(context).getString(Settings.AUTO_CAR, "");
            if (!chosen.isEmpty() && !chosen.equalsIgnoreCase(address)) return;
            // Android itself manages the watcher for an associated car. Do not
            // also start an idle foreground relay on every Bluetooth broadcast.
            if (PresenceSetup.managed(context)) return;
            if (disconnected) {
                if (!address.equalsIgnoreCase(Settings.get(context).getString(Settings.LAST_BLUETOOTH_DEVICE, ""))) return;
                Settings.get(context).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, false).apply();
                Diagnostics.log(context, "Car Bluetooth disconnected; ending idle relay service");
                if (!RelayService.connected) context.stopService(new Intent(context, RelayService.class));
                return;
            }
            Settings.get(context).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, true)
                    .putString(Settings.LAST_BLUETOOTH_DEVICE, address).apply();
            Diagnostics.log(context, "Paired Bluetooth " + (connected ? "ACL" : "audio profile") + " connected; waking relay");
            RelayService.start(context, "Bluetooth connection");
        } catch (RuntimeException e) {
            Diagnostics.log(context, "Bluetooth automatic start failed: " + e);
        }
    }
}
