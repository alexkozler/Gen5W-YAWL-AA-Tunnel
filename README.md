# YAWL AA Tunnel

<img src="icon.svg" width="96" alt="YAWL AA Tunnel icon">

Part of the [YAWL](https://github.com/alexkozler/Gen5W-YAWL) family (Yet Another Wireless Library). Share your Android phone's cellular connection with the stock Gen5W head unit over the existing wireless Android Auto Wi-Fi link.

**Experimental.** The rebranded tunnel has connected successfully on a Gen5W head unit and has been recognized by NEMESIS Manager's network policy. Intended for Android-based Gen5W head units running NEMESIS 1.17.4 and Android phones running Android 8.0 or newer.

## Downloads

[Download the NEMESIS package and Android companion APK](https://github.com/alexkozler/Gen5W-YAWL-AA-Tunnel/releases)

- **USB bundle** — extract to a FAT32 or exFAT USB drive and install through NEMESIS.
- **NEMESIS package** — standalone package ZIP for direct installation.
- **Phone APK** — sideload on your Android phone.

## Setup

Upgrading from Gen5W AA Internet? Uninstall the previous `nemesis.internet` package on the HU and the old Nemesis Internet phone app first. YAWL AA Tunnel uses new package and app IDs. Enable the link again after reinstalling.

1. Install the NEMESIS package and the companion APK.
2. Open **YAWL AA Tunnel** on the phone once and follow the setup prompts. Grant Nearby Devices and notification permissions, approve the battery optimization exemption, and turn off unused-app restrictions if prompted. Select your paired car. On Android 12 and newer, approve Android's companion-device association to enable system-managed automatic startup. The app enables automatic relay when setup is complete.
3. Connect wireless Android Auto normally.
4. Launch **YAWL AA Tunnel** on the head unit and tap **Enable link** in Status.
5. Use **Test internet** on the head unit to check connectivity.

The relay and head unit service reconnect automatically. By default, the HU's internet tunnel is active only during wireless Android Auto projection. No additional pairing code or VPN permission prompt is required. The phone can continue using cellular data for its own apps.

The apps automatically detect the Wi-Fi peer. IP address and projection TCP port overrides are available for nonstandard configurations. After one-time setup, the companion can stay closed and restores automatic startup after a phone reboot. Android binds a lightweight watcher while the associated car is connected. A verified HU tunnel handshake starts the foreground relay, which stops when the tunnel ends. The watcher can catch the next AA session even if the car's Bluetooth remains connected. Older Android versions and phones without a companion association use Bluetooth broadcasts to start foreground discovery, which can remain active while the selected car is connected.

Phone version 0.3.1 works with both the 0.3.0 and 0.3.2 HU packages. Open the updated phone app once to complete the setup flow. The phone app's setup control also allows you to change the car or revisit permission and battery settings.

The head unit app uses the same title bar, section navigation, day/night theme and settings controls as YAWL Wireless and YAWL EV.

## Architecture

- A NEMESIS-managed root service observes established Android Auto connections using socket tables and the stock projection process. The HU and phone can initiate the secondary Wi-Fi connection in either direction. HU relay sockets bind to the projection interface, including when a wired debugging interface shares its subnet.
- The HU establishes its own TUN device and temporary routing policy for public IPv4 TCP and UDP traffic. The service also configures KitKat's resolver and narrowly scoped firewall rules, preserving existing projection allowlists and HMG-API's managed network rules. Local vehicle and projection subnets use their existing routes.
- The Android companion detects the Wi-Fi IP and access point using network information, interface addresses and DHCP data. Cellular sockets are explicitly bound to mobile data during a relay session.
- Installation is a standard data-partition APK and service package, independent of the wireless projection package. A separate recovery process removes the package's runtime network changes when the service exits.

This experimental version supports IPv4 TCP and UDP, including DNS. The head unit requires a TUN-capable kernel and compatible KitKat networking commands. The phone needs access to the projection Wi-Fi interface. While the tunnel is active, the package can publish its own virtual default route (`enyawl0`) for NEMESIS Manager's existing network policy, preserving original stock routes in a temporary fallback table. Manager traffic is guarded against built-in modem fallback during that publication. The package withdraws the published route if it cannot preserve the stock routing policy. The Android framework may still report the stock network type because these are kernel-level routes.

## Diagnostics

- The HU records discovery, connection, routing, DNS and cleanup events in NEMESIS's `yawl.aa.tunnel/internet.log` service log. **Logs** displays the recent service output, and **Copy to USB** saves a diagnostic report on a mounted USB drive.
- The companion's **View logs** and **Export logs** controls provide local connection and network diagnostics.

## Build

Requires Python 3, JDK 21, Android SDK platform 36, Android SDK build tools 36.1.0 and NDK 27.2.12479018.

```sh
python build.py --sdk /path/to/android-sdk --jdk /path/to/jdk
```

The build produces signed APKs and NEMESIS ZIP packages in `dist/`. A local development signing keystore is generated and reused in `build/`.

## Attribution

Based in part on [Gnirehtet](https://github.com/Genymobile/gnirehtet). Built for [NEMESIS](https://github.com/xwtk/hmg_nemesis), with the 1.18.0 color palette. See [third-party notices and licenses](third-party/NOTICE.md).
