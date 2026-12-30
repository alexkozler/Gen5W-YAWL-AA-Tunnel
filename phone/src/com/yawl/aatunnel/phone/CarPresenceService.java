package com.yawl.aatunnel.phone;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceService;
import android.companion.DevicePresenceEvent;
import com.yawl.aatunnel.Settings;

/** Android binds this watcher while the associated car's Bluetooth is connected, and for that long the phone looks for it. */
public final class CarPresenceService extends CompanionDeviceService {
    private boolean present, bluetoothPresent, blePresent;

    @Override public void onDeviceAppeared(String address) {
        if (selected(address)) carPresent();
    }

    @Override public void onDeviceDisappeared(String address) {
        if (selected(address)) carLeft();
    }

    @Override public void onDeviceAppeared(AssociationInfo association) {
        if (association.getDeviceMacAddress() != null && selected(association.getDeviceMacAddress().toString())) carPresent();
    }

    @Override public void onDeviceDisappeared(AssociationInfo association) {
        if (association.getDeviceMacAddress() != null && selected(association.getDeviceMacAddress().toString())) carLeft();
    }

    @Override public void onDevicePresenceEvent(DevicePresenceEvent event) {
        int selected = PresenceSetup.selectedAssociation(this);
        if (selected < 0 || event.getAssociationId() != selected) return;
        switch (event.getEvent()) {
            case DevicePresenceEvent.EVENT_BT_CONNECTED:
                bluetoothPresent = true;
                break;
            case DevicePresenceEvent.EVENT_BT_DISCONNECTED:
                bluetoothPresent = false;
                break;
            case DevicePresenceEvent.EVENT_BLE_APPEARED:
                blePresent = true;
                break;
            case DevicePresenceEvent.EVENT_BLE_DISAPPEARED:
                blePresent = false;
                break;
            default:
                return;
        }
        if (bluetoothPresent || blePresent) carPresent();
        else carLeft();
    }

    private boolean selected(String address) {
        return address != null && address.equalsIgnoreCase(Settings.get(this).getString(Settings.AUTO_CAR, ""));
    }

    private void carPresent() {
        if (present || !Settings.get(this).getBoolean(Settings.ENABLED, false)) return;
        present = true;
        Settings.get(this).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, true).apply();
        Diagnostics.log(this, "The car's Bluetooth is connected");
        CarLink.hold(this, CarPresenceService.class);
    }

    private void carLeft() {
        if (!present) return;
        present = false;
        Settings.get(this).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, false).apply();
        Diagnostics.log(this, "The car's Bluetooth is gone");
        CarLink.release(CarPresenceService.class);
    }

    @Override public void onDestroy() { carLeft(); super.onDestroy(); }
}
