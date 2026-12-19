package com.yawl.aatunnel.phone;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import com.yawl.aatunnel.Settings;

/** System-managed observation of the user's already paired car on Android 12 and later. */
final class PresenceSetup {
    private PresenceSetup() {}

    static boolean supported(Context context) {
        return Build.VERSION.SDK_INT >= 31
                && context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP);
    }

    static boolean associated(Context context, String address) {
        if (!supported(context) || address == null || address.isEmpty()) return false;
        CompanionDeviceManager manager = context.getSystemService(CompanionDeviceManager.class);
        if (manager == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33) return associationId(manager, address) >= 0;
            for (String associated : manager.getAssociations()) if (address.equalsIgnoreCase(associated)) return true;
        } catch (RuntimeException e) { Diagnostics.log(context, "Companion association unavailable: " + e); }
        return false;
    }

    static boolean managed(Context context) {
        return Settings.get(context).getBoolean(Settings.PRESENCE_READY, false)
                && associated(context, Settings.get(context).getString(Settings.AUTO_CAR, ""));
    }

    static int selectedAssociation(Context context) {
        if (Build.VERSION.SDK_INT < 33 || !supported(context)) return -1;
        CompanionDeviceManager manager = context.getSystemService(CompanionDeviceManager.class);
        if (manager == null) return -1;
        try { return associationId(manager, Settings.get(context).getString(Settings.AUTO_CAR, "")); }
        catch (RuntimeException e) { return -1; }
    }

    private static int associationId(CompanionDeviceManager manager, String address) {
        for (AssociationInfo association : manager.getMyAssociations()) {
            if (association.getDeviceMacAddress() != null && address.equalsIgnoreCase(association.getDeviceMacAddress().toString()))
                return association.getId();
        }
        return -1;
    }

    static boolean restore(Context context) {
        String address = Settings.get(context).getString(Settings.AUTO_CAR, "");
        if (!Settings.get(context).getBoolean(Settings.ENABLED, false) || !associated(context, address)) {
            Settings.get(context).edit().putBoolean(Settings.PRESENCE_READY, false).apply();
            return false;
        }
        try {
            CompanionDeviceManager manager = context.getSystemService(CompanionDeviceManager.class);
            if (Build.VERSION.SDK_INT >= 36) {
                manager.startObservingDevicePresence(new ObservingDevicePresenceRequest.Builder()
                        .setAssociationId(associationId(manager, address)).build());
            } else {
                manager.startObservingDevicePresence(address);
            }
            Settings.get(context).edit().putBoolean(Settings.PRESENCE_READY, true).apply();
            Diagnostics.log(context, "Android companion-device presence observation enabled");
            return true;
        } catch (Exception e) {
            Settings.get(context).edit().putBoolean(Settings.PRESENCE_READY, false).apply();
            Diagnostics.log(context, "Companion presence start failed: " + e);
            return false;
        }
    }

    static void stop(Context context) {
        String address = Settings.get(context).getString(Settings.AUTO_CAR, "");
        Settings.get(context).edit().putBoolean(Settings.PRESENCE_READY, false).apply();
        if (!associated(context, address)) return;
        try {
            CompanionDeviceManager manager = context.getSystemService(CompanionDeviceManager.class);
            if (Build.VERSION.SDK_INT >= 36) {
                manager.stopObservingDevicePresence(new ObservingDevicePresenceRequest.Builder()
                        .setAssociationId(associationId(manager, address)).build());
            } else {
                manager.stopObservingDevicePresence(address);
            }
        } catch (Exception e) { Diagnostics.log(context, "Companion presence stop: " + e); }
    }
}
