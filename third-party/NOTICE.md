# Upstream code and design references

YAWL AA Tunnel as a whole is under the GNU AGPL 3.0 (`LICENSE` in the source and in the NEMESIS package). The parts below keep the licenses named with them. The projects it learned from without taking code are in the README's credits.

- The Java IPv4/TCP/UDP relay derives from Genymobile Gnirehtet v2.5.1, commit `67e1fafcc2cb8bbe0f04606ddb2b108dee9bebb6` (Apache License 2.0). Modified for cellular socket binding, a Wi-Fi-only client endpoint, heartbeat frames, a session that ends on request, destination and connection limits, and reuse of idle UDP connections. https://github.com/Genymobile/gnirehtet
- `tools/make_nemesis_package.py` is the package builder from the NEMESIS v1.17.4 release, under the GNU AGPL 3.0. https://github.com/xwtk/hmg_nemesis/tree/v1.17.4
- The UI uses the color palette and button styling of NEMESIS `release/nemesis-1.18.0`, commit `ed014f713bc6d9fc935c3e16f0656ad2488f2c86`. https://github.com/xwtk/hmg_nemesis/tree/release/nemesis-1.18.0
- The head unit title bar, navigation, list controls, logs and keypad use the YAWL Wireless and YAWL EV UI components from Gen5W-YAWL, commit `2dd6f61`, under the GNU AGPL 3.0, adapted to the AA Tunnel service. https://github.com/alexkozler/Gen5W-YAWL
- The root daemon is statically linked using the Android NDK. The build includes the NDK and toolchain notices with the NEMESIS package.
