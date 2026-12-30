#!/usr/bin/env python3
"""Build both signed APKs, the Nemesis package, and a ready-to-extract USB bundle."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
DIST = ROOT / "dist"
# The version is the NEMESIS package's; the apps and the service get it from here.
VERSION = next(line.split("=", 1)[1].strip() for line in (ROOT / "package/NEMESIS.data").read_text(encoding="utf-8").splitlines()
               if line.startswith("package-version="))
VERSION_CODE = sum(int(part) * factor for part, factor in zip(VERSION.split("."), (10000, 100, 1)))


def run(*args):
    subprocess.run([str(a) for a in args], check=True)


def build_native(ndk, target, out):
    host = "windows-x86_64" if os.name == "nt" else "linux-x86_64"
    suffix = ".exe" if os.name == "nt" else ""
    bin_dir = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    out.parent.mkdir(parents=True, exist_ok=True)
    run(bin_dir / ("clang" + suffix), "--target=" + target, "-static", "-Os", "-fPIE",
        "-Wall", "-Wextra", "-Wshadow", "-Werror", f'-DVERSION="{VERSION}"', "-ffunction-sections", "-fdata-sections", "-Wl,--gc-sections",
        ROOT / "native/internet.c", "-o", out)
    run(bin_dir / ("llvm-strip" + suffix), "--strip-all", out)


def build_app(name, min_api, sdk, tools, java, javac, keystore, keytool):
    work = BUILD / name
    work.mkdir(parents=True, exist_ok=True)
    classes = work / "classes"
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir()
    dex = work / "dex"
    dex.mkdir(exist_ok=True)
    for old in dex.glob("*.dex"):
        old.unlink()
    source = sorted((ROOT / "common/src").rglob("*.java")) + sorted((ROOT / name / "src").rglob("*.java"))
    res = work / "resources.apk"
    suffix = ".exe" if os.name == "nt" else ""
    resources = ["-S", ROOT / "common/res"]
    app_resources = ROOT / name / "res"
    if app_resources.is_dir():
        generated = work / "generated"
        generated.mkdir(exist_ok=True)
        resources = ["-S", app_resources, *resources, "--auto-add-overlay", "-J", generated]
    run(tools / ("aapt" + suffix), "package", "-f", "-M", ROOT / name / "AndroidManifest.xml",
        "--version-code", VERSION_CODE, "--version-name", VERSION,
        *resources, "-A", ROOT / "third-party", "-I", sdk, "-F", res)
    if app_resources.is_dir():
        source.extend(sorted(generated.rglob("R.java")))
    argfile = work / "sources.txt"
    argfile.write_text("\n".join('"' + str(p).replace("\\", "/") + '"' for p in source), encoding="utf-8")
    boot = str(sdk) + os.pathsep + str(tools / "core-lambda-stubs.jar")
    run(javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-bootclasspath", boot,
        "-classpath", sdk, "-d", classes, "@" + str(argfile))
    class_jar = work / "classes.jar"
    with zipfile.ZipFile(class_jar, "w", zipfile.ZIP_DEFLATED) as archive:
        for p in sorted(classes.rglob("*.class")):
            archive.write(p, p.relative_to(classes).as_posix())
    run(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", min_api,
        "--lib", sdk, "--release", "--output", dex, class_jar)
    unsigned = work / "unsigned.apk"
    shutil.copyfile(res, unsigned)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as archive:
        for p in sorted(dex.glob("*.dex")):
            archive.write(p, p.name)
    aligned = work / "aligned.apk"
    run(tools / ("zipalign" + suffix), "-f", "4", unsigned, aligned)
    if not keystore.is_file():
        run(keytool, "-genkeypair", "-keystore", keystore, "-storepass", "yawl-aa-tunnel", "-keypass", "yawl-aa-tunnel",
            "-alias", "aa-tunnel", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=YAWL AA Tunnel Development")
    out = work / ("YawlAATunnelHU.apk" if name == "hu" else "YawlAATunnelPhone.apk")
    run(java, "-jar", tools / "lib/apksigner.jar", "sign", "--ks", keystore, "--ks-pass", "pass:yawl-aa-tunnel",
        "--key-pass", "pass:yawl-aa-tunnel", "--ks-key-alias", "aa-tunnel", "--min-sdk-version", min_api,
        "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--out", out, aligned)
    run(java, "-jar", tools / "lib/apksigner.jar", "verify", "--verbose", "--min-sdk-version", min_api, out)
    run(tools / ("aapt" + suffix), "dump", "badging", out)
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get("ANDROID_HOME", r"C:\Program Files (x86)\Android\android-sdk")))
    parser.add_argument("--jdk", type=Path, default=Path(os.environ.get("JAVA_HOME", r"C:\Program Files\Android\openjdk\jdk-21.0.13.1")))
    parser.add_argument("--platform", default="android-36")
    parser.add_argument("--build-tools", default="36.1.0")
    parser.add_argument("--ndk", type=Path, help="Android NDK directory (defaults to SDK/ndk/27.2.12479018)")
    parser.add_argument("--keystore", type=Path, help="Existing development signing key; defaults to build/yawl-aa-tunnel.keystore")
    args = parser.parse_args()
    sdk = args.sdk / "platforms" / args.platform / "android.jar"
    tools = args.sdk / "build-tools" / args.build_tools
    suffix = ".exe" if os.name == "nt" else ""
    java, javac, keytool = [args.jdk / "bin" / (name + suffix) for name in ("java", "javac", "keytool")]
    BUILD.mkdir(exist_ok=True)
    DIST.mkdir(exist_ok=True)
    run(sys.executable, ROOT / "tools/generate_icon.py")
    keystore = args.keystore or BUILD / "yawl-aa-tunnel.keystore"
    ndk = args.ndk or args.sdk / "ndk/27.2.12479018"
    # Statically link the 32-bit ARM daemon. It only uses Linux socket/TUN/ioctl APIs.
    build_native(ndk, "armv7a-linux-androideabi21", ROOT / "package/bin/yawl-aa-tunnel")
    for source, destination in (("NOTICE", "NDK-NOTICE.txt"), ("NOTICE.toolchain", "NDK-TOOLCHAIN-NOTICE.txt")):
        if (ndk / source).is_file():
            shutil.copyfile(ndk / source, ROOT / "package" / destination)
    hu = build_app("hu", 19, sdk, tools, java, javac, keystore, keytool)
    phone = build_app("phone", 26, sdk, tools, java, javac, keystore, keytool)
    app = ROOT / "package/app"
    app.mkdir(exist_ok=True)
    shutil.copyfile(hu, app / "YawlAATunnelHU.apk")
    shutil.copyfile(phone, DIST / f"YAWL-AA-Tunnel-Phone-{VERSION}.apk")
    shutil.copyfile(ROOT / "third-party/Gnirehtet-LICENSE.txt", ROOT / "package/THIRD-PARTY-LICENSE.txt")
    shutil.copyfile(ROOT / "LICENSE", ROOT / "package/LICENSE")
    package = DIST / f"yawl.aa.tunnel-{VERSION}.zip"
    run(sys.executable, ROOT / "tools/make_nemesis_package.py", ROOT / "package", "-o", package)
    path = "packages/" + package.name
    with zipfile.ZipFile(DIST / f"YAWL-AA-Tunnel-{VERSION}-USB.zip", "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("NEMESIS.data", f"[nemesis]\nversion=1.0\ntype=install\npath={path}\n")
        archive.write(package, path)
    print(f"Built signed artifacts in {DIST}")


if __name__ == "__main__":
    main()
