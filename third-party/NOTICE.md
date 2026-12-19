# Upstream code and design references

- The Java IPv4/TCP/UDP relay derives from Genymobile Gnirehtet v2.5.1, commit `67e1fafcc2cb8bbe0f04606ddb2b108dee9bebb6` (Apache License 2.0). Modified for cellular socket binding, a Wi-Fi-only client endpoint, heartbeat frames, and destination/connection limits. https://github.com/Genymobile/gnirehtet
- `tools/make_nemesis_package.py` is the package builder from the NEMESIS v1.17.4 release, under the GNU AGPL 3.0. https://github.com/xwtk/hmg_nemesis/tree/v1.17.4
- The UI uses the color palette and button styling of NEMESIS `release/nemesis-1.18.0`, commit `ed014f713bc6d9fc935c3e16f0656ad2488f2c86`, with original mobile and landscape layouts. https://github.com/xwtk/hmg_nemesis/tree/release/nemesis-1.18.0
- The root daemon is statically linked using the Android NDK. The build includes the NDK and toolchain notices with the NEMESIS package.
