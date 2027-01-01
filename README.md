# YAWL AA Tunnel

<img src="icon.svg" width="96" alt="YAWL AA Tunnel icon">

Yet Another Wireless Library Android Auto Tunnel. Share your Android phone's cellular connection with the stock Gen5W head unit over the existing wireless Android Auto Wi-Fi link.

**Experimental.** The rebranded tunnel has connected successfully on a Gen5W head unit and has been recognized by NEMESIS Manager's network policy. Intended for Android-based Gen5W head units running NEMESIS 1.17.4 and Android phones running Android 8.0 or newer.

## Downloads

[Download the NEMESIS package and Android companion APK](https://github.com/alexkozler/Gen5W-YAWL-AA-Tunnel/releases)

- **USB bundle** — extract to a FAT32 or exFAT USB drive and install through NEMESIS.
- **NEMESIS package** — standalone package ZIP for direct installation.
- **Phone APK** — sideload on your Android phone.

## Setup

1. Install the NEMESIS package and the companion APK.
2. Open **YAWL AA Tunnel** on the phone once and follow the setup prompts. Grant Nearby Devices and notification permissions, approve the battery optimization exemption, and turn off unused-app restrictions if prompted. Select your paired car. On Android 12 and newer, approve Android's companion-device association to enable system-managed automatic startup. The app enables automatic relay when setup is complete.
3. Connect wireless Android Auto normally.
4. Launch **YAWL AA Tunnel** on the head unit and tap **Enable link** in Status.
5. Use **Test internet** on the head unit to check connectivity.

The relay and head unit service reconnect automatically. By default, the HU's internet tunnel is active only during wireless Android Auto projection. No additional pairing code or VPN permission prompt is required. The phone can continue using cellular data for its own apps.

It can be installed beside other packages that bring internet, such as [USB Ethernet](https://github.com/tewan/gen5w-USB-Ethernet) or YAWL USB Tether. One connection is used at a time. If another one goes first, Status says so, the tunnel takes nothing and leaves the phone alone. The link starts by itself when that connection ends. If Status says that some apps' DNS is set by another package, everything goes over the phone, but these apps look names up the way that package wants.

The apps automatically detect the Wi-Fi peer. IP address and projection TCP port overrides are available for nonstandard configurations. After one-time setup, the companion can stay closed and restores automatic startup after a phone reboot. Android binds a lightweight watcher while the associated car is connected. A verified HU tunnel handshake starts the foreground relay, which stops when the tunnel ends. The watcher can catch the next AA session even if the car's Bluetooth remains connected. Older Android versions and phones without a companion association use Bluetooth broadcasts to start the foreground relay, which waits while the selected car is connected. Started by hand, by any paired device or after a phone restart, it ends after two minutes without a car.

Phone versions from 0.3.1 on and HU packages from 0.3.0 on work with each other. NEMESIS removes an app's settings on every update. From 0.3.4 on the package carries them over; after the update *to* 0.3.4, tap **Enable link** once more. Open the updated phone app once to complete the setup flow. The phone app's setup control also allows you to change the car or revisit permission and battery settings.

## Architecture

- Both sides sleep until something happens. The car's service waits for the kernel's network messages (interfaces, addresses, routes, rules), the car's own signals that Android Auto started or ended, the phone's call, and the app. The phone waits for Android's messages about Wi-Fi, mobile data, Android Auto and the car. The one regular signal is a heartbeat every five seconds during a link: nothing else tells when the other side vanishes without a word. For the first half minute it is also when the tunnel asks again for DNS that another package holds, because Android does not tell when that is given back.
- When Android Auto starts, the root service finds its connection in the socket tables and the stock projection process. The HU and phone can initiate the secondary Wi-Fi connection in either direction. HU relay sockets bind to the projection interface, including when a wired debugging interface shares its subnet.
- The HU establishes its own TUN device and temporary routing policy for public IPv4 TCP and UDP traffic. The service also configures KitKat's resolver and narrowly scoped firewall rules, preserving existing projection allowlists and HMG-API's managed network rules. Local vehicle and projection subnets use their existing routes.
- Of several connections, the one whose routing rule is asked first has the head unit's traffic. The tunnel's rule has the number 17690 and is known by its table, 197, as others may use the same number. KitKat keeps one DNS choice for each Android user and refuses a second one: users for whom another package has chosen are left out, everybody else gets the tunnel's. Only what was given is given back. After a setup that failed, the next change by others in the network is a reason to try again, up to six times.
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

The version is in `package/NEMESIS.data` and nowhere else.

## Tests

```sh
bash tests/run.sh
```

Requires Docker. The car's service and the phone's relay run in containers with a network of their own: traffic and many connections, Android Auto and Wi-Fi coming and going, a killed service, a side that falls silent, and other packages' connections, DNS and rules beside the link.

## License

YAWL AA Tunnel is copyright (C) 2026 Alex Kozler. It is free software under the [GNU Affero General Public License, version 3](LICENSE) (AGPL-3.0), and comes without any warranty. The packet relay in `phone/src/com/genymobile/gnirehtet/` comes from Gnirehtet and keeps its own license, the [Apache License 2.0](third-party/Gnirehtet-LICENSE.txt).

## Credits

YAWL AA Tunnel was made with other people's work open next to it. This is the whole list: what is in here, what taught us something, and what we only read. Exact versions of the included code are in the [third-party notices](third-party/NOTICE.md).

### Code in YAWL AA Tunnel that came from others

- **[Gnirehtet](https://github.com/Genymobile/gnirehtet)** by Genymobile (Apache-2.0): the phone's IPv4, TCP and UDP relay, modified to send over mobile data and to talk only to the head unit.
- **[NEMESIS](https://github.com/xwtk/hmg_nemesis)** by xwtk, JacobPantuso and its contributors (AGPL-3.0): the platform it runs on, the package builder in `tools/`, the color palette, and NEMESIS Manager's interface code, which the head unit app uses by way of YAWL.
- **[YAWL Wireless and YAWL EV](https://github.com/alexkozler/Gen5W-YAWL)** (AGPL-3.0): the head unit app's pages, lists, logs and keypad. YAWL has [credits of its own](https://github.com/alexkozler/Gen5W-YAWL#credits).
- **Android NDK**: the root service is statically linked with it. Its notices are in the NEMESIS package.

### Learned from

Ideas and how the car behaves. No code was copied from these.

| Project | License | What the tunnel owes it |
|---|---|---|
| [hmgapi-wireless-cp-aa](https://github.com/Open-HMG/hmgapi-wireless-cp-aa) (HMG-API) | AGPL-3.0 | how the car's projection Wi-Fi is laid out: interfaces, addresses and firewall chains |
| [HMG-API](https://github.com/Open-HMG/HMG-API) | AGPL-3.0 | how its network rules are ordered and checked, so that the tunnel leaves them in place |
| [DataProxy](https://github.com/Sir-MmD/dataproxy) | MIT | the idea of a phone app that sends another device's traffic out over mobile data |
| [Android's own source](https://android.googlesource.com/platform/libcore/) (KitKat) | see its notices | how the head unit's Android version handles sockets |
| [USB Ethernet](https://github.com/tewan/gen5w-USB-Ethernet) by tewan | GPL-2.0 | what it takes to live beside other internet packages, worked out with its author |
| [AndroidX Car App Library](https://github.com/androidx/androidx/tree/androidx-main/car/app) | Apache-2.0 | how a phone tells its apps that Android Auto connected |

### Also read

Looked at while choosing how to build it, nothing taken: [HevSocks5Tunnel](https://github.com/heiher/hev-socks5-tunnel) and [SocksTun](https://github.com/heiher/sockstun) (both MIT), and [Gen5W-BT-Bridge](https://github.com/alexkozler/Gen5W-BT-Bridge) (0BSD).

Something missing or wrong? Open an issue and it gets fixed.
