"""Read-only checks for the local native upgrade of the direct 1.8.0 Android APK."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile

# Released direct APK. Play 65 and side-by-side phone previews are different targets.
DIRECT_18 = "4712fd0552214809832de94c2a3e7734eff5497a4c591ef1b62432e3c53edfda"
PACKAGE = "app.droppedneedle.mobile"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def check_audio(apk):
    """An upgrade must still play offline Apple Lossless on every shipping ABI."""
    names = set(apk.namelist())
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
        for library in ("ffmpegJNI", "avcodec", "avutil", "swresample"):
            entry = f"lib/{abi}/lib{library}.so"
            require(entry in names and apk.getinfo(entry).file_size > 0, f"Missing {entry}.")
    assets = Path(__file__).resolve().parents[1] / "android/third_party/alac/assets"
    for notice in ("NOTICE.txt", "Apache-2.0.txt", "LGPL-2.1.txt"):
        item = "licenses/alac/" + notice
        entry = "assets/" + item
        require(entry in names and apk.read(entry) == (assets / item).read_bytes(),
                f"Missing or stale {entry}.")
    renderer = b"Landroidx/media3/decoder/ffmpeg/FfmpegAudioRenderer;"
    require(any(renderer in apk.read(name) for name in names if re.fullmatch(r"classes[0-9]*[.]dex", name)),
            "Missing Media3 FFmpeg renderer.")


def check_reader(apk, expected):
    # Check embedded localStorage code as well as the two external JS resources.
    dex = [name for name in apk.namelist() if re.fullmatch(r"classes[0-9]*[.]dex", name)]
    require(dex, "No compiled Android code in " + str(apk.filename))
    found = any(b"dn.mobile.boards.v2." in apk.read(name) for name in dex)
    require(found == expected, f"Expected 1.8 Home reader present={expected} in {apk.filename}.")
    assets = Path(__file__).resolve().parents[1] / "android/phone/src/legacy/assets"
    for script in ("legacy/earlier_player_layouts.js", "legacy/earlier_saved_queues.js"):
        entry = "assets/" + script
        if expected:
            require(entry in apk.namelist() and apk.read(entry) == (assets / script).read_bytes(),
                    f"Missing or stale 1.8 import script {script}.")
        else:
            require(entry not in apk.namelist(), f"Unexpected {script} in {apk.filename}.")


def inspect(original, candidate, unsigned, direct_updates=False):
    require(hashlib.sha256(original.read_bytes()).hexdigest() == DIRECT_18,
            "Expected the released GitHub 1.8.0 APK as the original.")
    sdk = Path(os.environ["ANDROID_HOME"])
    analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
    versions = [p for p in (sdk / "build-tools").iterdir()
                if re.fullmatch(r"\d+\.\d+\.\d+", p.name) and (p / "apksigner").is_file()]
    require(versions, "Install Android SDK build tools.")
    tools = max(versions, key=lambda p: tuple(map(int, p.name.split("."))))

    def signer(apk):
        output = subprocess.check_output([tools / "apksigner", "verify", "--print-certs", apk], text=True)
        hashes = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", output, re.M)
        require(len(hashes) == 1, "Expected one verified signer.")
        return hashes[0]

    manifest = ET.fromstring(subprocess.check_output([analyzer, "manifest", "print", candidate]))
    expected_version = "2.0.0-beta.16" if direct_updates else "2.0.0-private.9"
    expected_code = "69" if direct_updates else "64"
    require(manifest.get("package") == PACKAGE and manifest.get(ANDROID + "versionCode") == expected_code
            and manifest.get(ANDROID + "versionName") == expected_version,
            f"Expected native {expected_version} with direct version code {expected_code}.")
    app = manifest.find("application")
    require(app is not None and app.get(ANDROID + "debuggable", "false") == "false"
            and app.get(ANDROID + "allowBackup") == "false"
            and app.get(ANDROID + "usesCleartextTraffic") == "false"
            and (direct_updates or app.get(ANDROID + "networkSecurityConfig") is None),
            "Check release flags, backup policy and network configuration.")
    for kind, name, exported, action in [
        ("activity", "MainActivity", "true", "android.intent.action.SEND"),
        ("receiver", "PlayerWidget", "false", "android.appwidget.action.APPWIDGET_UPDATE"),
    ]:
        full = PACKAGE + "." + name
        item = app.find(f"{kind}[@{ANDROID}name='{full}']")
        require(item is not None and item.get(ANDROID + "exported") == exported
                and item.find(f"intent-filter/action[@{ANDROID}name='{action}']") is not None,
                "Missing original component or changed exposure: " + full)
        require(item.get(ANDROID + "enabled", "true") == "true", "Disabled original component: " + full)
        code = subprocess.check_output([analyzer, "dex", "code", "--class", full, candidate], text=True)
        if direct_updates and kind == "activity":
            require(".super Lapp/otohari/phone/DirectActivity;" in code, "Missing direct updater entry point.")
            code = subprocess.check_output([analyzer, "dex", "code", "--class", "app.otohari.phone.DirectActivity",
                                            candidate], text=True)
        require(".super Lapp/otohari/phone/" + name + ";" in code, "Missing native implementation of " + full)
    colors = ("Original", "Snow", "Ocean", "Honey", "Coral", "Iris", "Mint", "Rose")
    launchers = [node for node in app if any(
        intent.find(f"category[@{ANDROID}name='android.intent.category.LAUNCHER']") is not None
        and intent.find(f"action[@{ANDROID}name='android.intent.action.MAIN']") is not None
        for intent in node.findall("intent-filter"))]
    require(len(launchers) == len(colors) and
            len({node.get(ANDROID + "icon") for node in launchers}) == len(colors),
            "Unexpected launcher entries or duplicate icons.")
    for color in colors:
        full = PACKAGE + ".Launcher" + color
        entry = next((node for node in launchers if node.get(ANDROID + "name") == full), None)
        require(entry is not None and entry.tag == "activity-alias" and entry.get(ANDROID + "icon")
                and entry.get(ANDROID + "exported") == "true"
                and entry.get(ANDROID + "targetActivity") == PACKAGE + ".MainActivity"
                and entry.get(ANDROID + "enabled") == ("true" if color == "Original" else "false"),
                "Invalid launcher alias: " + full)
    permissions = [node.get(ANDROID + "name") for node in manifest.findall("uses-permission")]
    providers = [node for node in app.findall("provider")
                 if node.get(ANDROID + "name") == "io.github.phillip9933.appupdater.UpdateFileProvider"]
    require(permissions.count("android.permission.REQUEST_INSTALL_PACKAGES") == int(direct_updates)
            and len(providers) == int(direct_updates), "Unexpected update permission or file provider.")
    if direct_updates:
        provider = providers[0]
        require(provider.get(ANDROID + "authorities") == PACKAGE + ".android-updates"
                and provider.get(ANDROID + "exported") == "false"
                and provider.get(ANDROID + "grantUriPermissions") == "true", "Unexpected updater exposure.")
        resources = subprocess.check_output([tools / "aapt2", "dump", "resources", candidate], text=True)
        network = re.search(r"resource (0x[0-9a-f]+) xml/direct_server_network\s+\(\) \(file\) (\S+)", resources)
        require(network and app.get(ANDROID + "networkSecurityConfig") == "@ref/" + network[1],
                "Missing Direct server policy.")
        policy = ET.fromstring(subprocess.check_output([analyzer, "resources", "xml", "--file", network[2], candidate]))
        require(policy.tag == "network-security-config" and [item.tag for item in policy] == ["base-config", "domain-config"]
                and policy[0].get("cleartextTrafficPermitted") == "false" and len(policy[0]) == 0
                and policy[1].get("cleartextTrafficPermitted") == "true" and len(policy[1]) == 1
                and policy[1][0].tag == "domain" and policy[1][0].get("includeSubdomains") == "true"
                and (policy[1][0].text or "").strip() == "local",
                "Direct must block cleartext by default and only permit .local.")
        enabled = re.search(r"resource (0x[0-9a-f]+) bool/dn_updates_supported\s+\(\) false\s+\(v26\) true",
                            resources)
        require(enabled and provider.get(ANDROID + "enabled") == "@ref/" + enabled[1],
                "The updater provider must be disabled before Android 8.")
    alias = app.find(f"activity-alias[@{ANDROID}name='{PACKAGE}.NowPlaying']")
    require(alias is not None and alias.get(ANDROID + "exported") == "false"
            and alias.get(ANDROID + "targetActivity") == PACKAGE + ".MainActivity",
            "Check the private Now Playing route.")
    subprocess.run([tools / "zipalign", "-c", "-P", "16", "4", candidate], check=True)
    with ZipFile(candidate) as apk:
        require(apk.testzip() is None, "Unreadable APK entry.")
        check_audio(apk)
        check_reader(apk, expected=True)
    if unsigned:
        print("Build checks passed. Signature comparison skipped. Do not install this output.")
        return
    require(signer(original) == signer(candidate), "The APK signer differs from the direct 1.8 APK.")
    print("Package and signer match the direct 1.8 APK. Installation and data migration still require a device test.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--unsigned", action="store_true", help="Skip certificate checks for local build inspection only")
    parser.add_argument("--direct-updates", action="store_true", help="Require the opt-in native GitHub updater")
    parser.add_argument("--standalone", type=Path, action="append", default=[],
                        help="Also check a separate phone or TV APK omits the 1.8 reader. Repeat for each APK.")
    args = parser.parse_args()
    for standalone in args.standalone:
        with ZipFile(standalone) as apk:
            check_reader(apk, expected=False)
        print(f"No 1.8 WebView importer in {standalone.name}.")
    inspect(args.original, args.candidate, args.unsigned, args.direct_updates)
