# YAWL AA Tunnel

<img src="icon.svg" width="96" alt="YAWL AA Tunnel icon">

Part of the [YAWL](https://github.com/alexkozler/Gen5W-YAWL) family (Yet Another Wireless Library). Share your Android phone's cellular connection with the stock Gen5W head unit over the existing wireless Android Auto Wi-Fi link.

**Experimental.** The original tunnel connected successfully on a Gen5W head unit. The rebranded build still needs vehicle validation. Intended for Android-based Gen5W head units running NEMESIS 1.17.4 and Android phones running Android 8.0 or newer.

## Downloads

[Download the NEMESIS package and Android companion APK](https://github.com/alexkozler/Gen5W-YAWL-AA-Tunnel/releases)

- **USB bundle** — extract to a FAT32 or exFAT USB drive and install through NEMESIS.
- **NEMESIS package** — standalone package ZIP for direct installation.
- **Phone APK** — sideload on your Android phone.

## Setup

Upgrading from Gen5W AA Internet? Uninstall the previous `nemesis.internet` package on the HU and the old Nemesis Internet phone app first. YAWL AA Tunnel uses new package and app IDs. Enable the link again after reinstalling.

1. Install the NEMESIS package and the companion APK.
2. Open **YAWL AA Tunnel** on the phone and tap **Enable automatic relay** once. Allow its foreground notification and Bluetooth permission for automatic startup. You may select a paired car in **Automatic startup device**.
3. Connect wireless Android Auto normally.
4. Launch **YAWL AA Tunnel** on the head unit and tap **Enable link**.
5. Use **Test internet** on the head unit to check connectivity.

The relay and head unit service reconnect automatically. By default, the HU's internet tunnel is active only during wireless Android Auto projection. No additional pairing code or VPN permission prompt is required. The phone can continue using cellular data for its own apps.

The apps automatically detect the Wi-Fi peer. IP address and projection TCP port overrides are available for nonstandard configurations. The companion stays available when its screen is closed and resumes after device reboot. Its Bluetooth receiver wakes the enabled service when a paired device connects, and a short wake lock allows the AA Wi-Fi link time to become available. If the phone's battery manager interferes, use **Background settings** in the companion to adjust its app battery settings.

## Architecture

- A NEMESIS-managed root service observes established Android Auto connections using socket tables and the stock projection process. The HU and phone can initiate the secondary Wi-Fi connection in either direction. HU relay sockets bind to the projection interface, including when a wired debugging interface shares its subnet.
- The HU establishes its own TUN device and temporary routing policy for public IPv4 TCP and UDP traffic. The service also configures KitKat's resolver and narrowly scoped firewall rules, preserving existing projection allowlists and HMG-API's managed network rules. Local vehicle and projection subnets use their existing routes.
- The Android companion detects the Wi-Fi IP and access point using network information, interface addresses and DHCP data. Cellular sockets are explicitly bound to mobile data during a relay session.
- Installation is a standard data-partition APK and service package, independent of the wireless projection package. A separate recovery process removes the package's runtime network changes when the service exits.

This experimental version supports IPv4 TCP and UDP, including DNS. The head unit requires a TUN-capable kernel and compatible KitKat networking commands. The phone needs access to the projection Wi-Fi interface. While the tunnel is active, the package can publish its own virtual default route (`enyawl0`) for NEMESIS Manager's existing network policy, preserving original stock routes in a temporary fallback table. Manager traffic is guarded against built-in modem fallback during that publication. The package withdraws the published route if it cannot preserve the stock routing policy. The Android framework may still report the stock network type because these are kernel-level routes.

## Diagnostics

- The HU records discovery, connection, routing, DNS and cleanup events in NEMESIS's `yawl.aa.tunnel/internet.log` service log. **View logs** displays the recent service output, and **Export to USB** saves a diagnostic report on a mounted USB drive.
- The companion's **View logs** and **Export logs** controls provide local connection and network diagnostics.

## Build

Requires Python 3, JDK 21, Android SDK platform 36, Android SDK build tools 36.1.0 and NDK 27.2.12479018.

```sh
python build.py --sdk /path/to/android-sdk --jdk /path/to/jdk
```

The build produces signed APKs and NEMESIS ZIP packages in `dist/`. A local development signing keystore is generated and reused in `build/`.

## Attribution

Based in part on [Gnirehtet](https://github.com/Genymobile/gnirehtet). Built for [NEMESIS](https://github.com/xwtk/hmg_nemesis), with the 1.18.0 color palette. See [third-party notices and licenses](third-party/NOTICE.md).
