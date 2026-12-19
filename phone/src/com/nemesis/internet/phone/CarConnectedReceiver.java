package com.nemesis.internet.phone;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.nemesis.internet.Settings;

/** A system Bluetooth connection event can bring the enabled relay back when the app is closed. */
public final class CarConnectedReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Settings.get(context).getBoolean(Settings.ENABLED, false)) return;
        String action = intent.getAction();
        boolean acl = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
        boolean profile = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action);
        if (!acl && (!profile || intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED)) return;
        try {
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) return;
            String chosen = Settings.get(context).getString(Settings.AUTO_CAR, "");
            if (!chosen.isEmpty() && !chosen.equalsIgnoreCase(device.getAddress())) return;
            // The trigger only wakes discovery. A cellular relay still requires a real HU handshake.
            Diagnostics.log(context, "Paired Bluetooth " + (acl ? "ACL" : "audio profile") + " connected; waking relay");
            RelayService.start(context, "Bluetooth connection");
        } catch (RuntimeException e) {
            Diagnostics.log(context, "Bluetooth automatic start failed: " + e);
        }
    }
}
