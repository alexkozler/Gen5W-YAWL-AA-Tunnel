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
4. Launch **Nemesis Internet** on the head unit and tap **Enable link**. Accept Android's one-time VPN permission prompt.
5. Use **Test internet** on the head unit to check connectivity.

The relay and head unit service reconnect automatically. By default, the HU's VPN is active only during wireless Android Auto projection. No additional pairing code is required. The phone can continue using cellular data for its own apps.

The apps automatically detect the Wi-Fi peer. IP address and projection TCP port overrides are available for nonstandard configurations. The companion stays available when its screen is closed and resumes after device reboot. If the phone's battery manager interferes, use **Background settings** in the companion to adjust its app battery settings.

## Architecture

- A NEMESIS-managed service observes the active projection connection and starts the HU's Android `VpnService`.
- The HU routes public IPv4 TCP and UDP traffic through a secondary connection on the projection Wi-Fi link. Local vehicle and projection subnets stay directly reachable.
- The Android companion accepts connections from the detected Wi-Fi access point and binds relayed internet sockets to cellular.
- Installation is a standard data-partition APK and service package, independent of the wireless projection package. The factory firmware remains untouched.

This experimental version supports IPv4 TCP and UDP, including DNS. The head unit's stock VPN framework and the phone's access to the projection Wi-Fi network must support the relevant Android APIs.

## Build

Requires Python 3, JDK 21, Android SDK platform 36, and Android SDK build tools 36.1.0.

```sh
python build.py --sdk /path/to/android-sdk --jdk /path/to/jdk
```

The build produces signed APKs and NEMESIS ZIP packages in `dist/`. A local development signing keystore is generated and reused in `build/`.

## Attribution

Based in part on [Gnirehtet](https://github.com/Genymobile/gnirehtet). Built for [NEMESIS](https://github.com/xwtk/hmg_nemesis), with the 1.18.0 color palette. See [third-party notices and licenses](third-party/NOTICE.md).
