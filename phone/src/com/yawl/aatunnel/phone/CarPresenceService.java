package com.yawl.aatunnel.phone;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceService;
import android.companion.DevicePresenceEvent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.PowerManager;
import com.yawl.aatunnel.Settings;

/** Android binds this lightweight watcher while the associated Bluetooth car is connected. */
public final class CarPresenceService extends CompanionDeviceService {
    private volatile boolean present;
    private boolean bluetoothPresent;
    private boolean blePresent;
    private Thread worker;
    private volatile WifiRelayDiscovery discovery;
    private ConnectivityManager networks;
    private boolean watchingWifi;
    private PowerManager.WakeLock wake;

    // A Wi-Fi change can accompany AA starting while the car's Bluetooth is already connected.
    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { wakeDiscovery("Wi-Fi available"); }
        @Override public void onLinkPropertiesChanged(Network network, android.net.LinkProperties properties) {
            if (!properties.getLinkAddresses().isEmpty()) wakeDiscovery("Wi-Fi address changed");
        }
    };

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

    private boolean enabled() { return present && Settings.get(this).getBoolean(Settings.ENABLED, false); }

    private synchronized void carPresent() {
        if (!Settings.get(this).getBoolean(Settings.ENABLED, false) || present) return;
        present = true;
        Settings.get(this).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, true).apply();
        Diagnostics.log(this, "Associated car connected; starting idle AA discovery");
        networks = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        wakeDiscovery("Car Bluetooth connected");
        try {
            networks.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build(), wifiCallback);
            watchingWifi = true;
        } catch (RuntimeException e) { Diagnostics.log(this, "Companion Wi-Fi callback unavailable: " + e); }
        if (worker == null || !worker.isAlive()) {
            worker = new Thread(this::discover, "yawl-car-presence");
            worker.start();
        }
    }

    private void discover() {
        try {
            while (enabled()) {
                if (RelayService.busy()) { pause(); continue; }
                try (WifiRelayDiscovery search = new WifiRelayDiscovery(this, RelayService::waitingStatus)) {
                    discovery = search;
                    WifiRelayDiscovery.Link link = search.await(() -> enabled() && !RelayService.busy());
                    discovery = null;
                    if (link == null) continue;
                    if (!enabled()) { link.close(); break; }
                    // The foreground relay takes the existing TCP socket, not a second connection.
                    RelayService.offer(this, link);
                    releaseWake();
                }
                pause();
            }
        } finally {
            discovery = null;
            synchronized (this) {
                if (worker == Thread.currentThread()) worker = null;
                // A quick Bluetooth reconnect can occur while the previous watcher exits.
                if (enabled()) {
                    worker = new Thread(this::discover, "yawl-car-presence");
                    worker.start();
                }
            }
        }
    }

    private synchronized void wakeDiscovery(String reason) {
        if (!enabled() || RelayService.connected) return;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power == null) return;
        if (wake == null) {
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yawl.aa.tunnel:car-discovery");
            wake.setReferenceCounted(false);
        }
        if (!wake.isHeld()) Diagnostics.log(this, "Idle discovery wake: " + reason);
        wake.acquire(45000);
    }

    private synchronized void releaseWake() {
        if (wake != null && wake.isHeld()) wake.release();
    }

    private synchronized void carLeft() {
        if (!present) return;
        present = false;
        Settings.get(this).edit().putBoolean(Settings.AUTO_CAR_CONNECTED, false).apply();
        WifiRelayDiscovery search = discovery;
        if (search != null) search.close();
        if (worker != null) worker.interrupt();
        if (watchingWifi) {
            try { networks.unregisterNetworkCallback(wifiCallback); } catch (IllegalArgumentException ignored) {}
            watchingWifi = false;
        }
        releaseWake();
        Diagnostics.log(this, "Associated car disconnected; idle watcher stopped");
        if (!RelayService.running) RelayService.waitingStatus("Automatic relay enabled", "Waiting for the car to connect.", "", "");
    }

    private void pause() {
        try { Thread.sleep(750); } catch (InterruptedException ignored) { }
    }

    @Override public void onDestroy() { carLeft(); super.onDestroy(); }
}
