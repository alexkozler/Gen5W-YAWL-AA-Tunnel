# Gen5W AA Internet

Share your Android phone's cellular connection with the stock Gen5W head unit over the existing wireless Android Auto Wi-Fi link.

**Experimental.** Vehicle validation is pending. Intended for Android-based Gen5W head units running NEMESIS 1.17.4 and Android phones running Android 8.0 or newer.

## Downloads

[Download the NEMESIS package and Android companion APK](https://github.com/alexkozler/Gen5W-AA-Internet/releases)

- **USB bundle** — extract to a FAT32 or exFAT USB drive and install through NEMESIS.
- **NEMESIS package** — standalone package ZIP for direct installation.
- **Phone APK** — sideload on your Android phone.

## Setup

1. Install the NEMESIS package and the companion APK.
2. Open **Nemesis Internet** on the phone and tap **Start relay** once. Keep the relay enabled, and allow its foreground notification.
3. Connect wireless Android Auto normally.
4. Launch **Nemesis Internet** on the head unit and tap **Enable link**.
5. Use **Test internet** on the head unit to check connectivity.

The relay and head unit service reconnect automatically. By default, the HU's internet tunnel is active only during wireless Android Auto projection. No additional pairing code or VPN permission prompt is required. The phone can continue using cellular data for its own apps.

The apps automatically detect the Wi-Fi peer. IP address and projection TCP port overrides are available for nonstandard configurations. The companion stays available when its screen is closed and resumes after device reboot. If the phone's battery manager interferes, use **Background settings** in the companion to adjust its app battery settings.

## Architecture

- A NEMESIS-managed root service observes established Android Auto connections using socket tables and the stock projection process. The HU and phone can initiate the secondary Wi-Fi connection in either direction.
- The HU establishes its own TUN device and temporary routing policy for public IPv4 TCP and UDP traffic. The service also configures KitKat's resolver and narrowly scoped firewall rules. Local vehicle and projection subnets use their existing routes.
- The Android companion detects the Wi-Fi IP and access point using network information, interface addresses and DHCP data. Cellular sockets are explicitly bound to mobile data during a relay session.
- Installation is a standard data-partition APK and service package, independent of the wireless projection package. A separate recovery process removes the package's runtime network changes when the service exits.

This experimental version supports IPv4 TCP and UDP, including DNS. The head unit requires a TUN-capable kernel and compatible KitKat networking commands. The phone needs access to the projection Wi-Fi interface.

## Diagnostics

- The HU records discovery, connection, routing, DNS and cleanup events in NEMESIS's `nemesis.internet/internet.log` service log. **View logs** displays the recent service output, and **Export to USB** saves a diagnostic report on a mounted USB drive.
- The companion's **View logs** and **Export logs** controls provide local connection and network diagnostics.

## Build

Requires Python 3, JDK 21, Android SDK platform 36, Android SDK build tools 36.1.0 and NDK 27.2.12479018.

```sh
python build.py --sdk /path/to/android-sdk --jdk /path/to/jdk
```

The build produces signed APKs and NEMESIS ZIP packages in `dist/`. A local development signing keystore is generated and reused in `build/`.

## Attribution

Based in part on [Gnirehtet](https://github.com/Genymobile/gnirehtet). Built for [NEMESIS](https://github.com/xwtk/hmg_nemesis), with the 1.18.0 color palette. See [third-party notices and licenses](third-party/NOTICE.md).
