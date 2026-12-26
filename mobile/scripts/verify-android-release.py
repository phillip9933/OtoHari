"""Inspect the final native R8 APK with SDK tools. No signing, keystore or device needed."""

import argparse
import os
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def inspect(apk, play, mapping):
    home = Path(os.environ["ANDROID_HOME"])
    analyzer = home / "cmdline-tools/latest/bin/apkanalyzer"
    tools = [p for p in (home / "build-tools").iterdir()
             if re.fullmatch(r"\d+\.\d+\.\d+", p.name) and (p / "aapt2").is_file()]
    require(tools, "Install the Android SDK build tools.")
    build_tools = max(tools, key=lambda p: tuple(map(int, p.name.split("."))))
    aapt = build_tools / "aapt2"
    subprocess.run([build_tools / "zipalign", "-c", "-P", "16", "4", apk], check=True)

    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args, apk], text=True)

    manifest = dump("xmltree", "--file", "AndroidManifest.xml")
    require(not re.search(r":debuggable\([^)]*\)=true", manifest), "Debuggable release.")
    require(re.search(r":allowBackup\([^)]*\)=false", manifest), "Backup policy missing.")
    require("app.droppedneedle.mobile.GoogleCastOptions" in manifest, "Missing Cast provider.")
    require(("REQUEST_INSTALL_PACKAGES" in manifest) != play, "Wrong installer policy.")
    # Resource shrinking shortens packaged paths. Resolve the actual XML through its ID.
    resources = dump("resources")

    def packaged_xml(attribute, name):
        config = re.search(r":" + attribute + r"\([^)]*\)=@(0x[0-9a-f]+)", manifest)
        require(config, f"Missing {attribute}.")
        resource = re.search(r"resource " + config[1] + r" xml/" + name + r"\s+\(\) \(file\) (\S+)", resources)
        require(resource, f"Cannot locate {name}.")
        return dump("xmltree", "--file", resource[1])

    require(re.search(r":fullBackupContent\([^)]*\)=false", manifest), "Legacy backup enabled.")
    rules = packaged_xml("dataExtractionRules", "native_data_extraction_rules")
    domains = {"root", "file", "database", "sharedpref", "external",
               "device_root", "device_file", "device_database", "device_sharedpref"}
    sections = re.split(r"E: (cloud-backup|device-transfer)\b", rules)
    require(set(sections[1::2]) == {"cloud-backup", "device-transfer"}, "Missing backup exclusions.")
    for name, section in zip(sections[1::2], sections[2::2]):
        excluded = {match[1] for entry in section.split("E: exclude")[1:]
                    if 'path="."' in entry and (match := re.search(r'domain="([^"]+)"', entry))}
        require(domains <= excluded, f"Incomplete {name} exclusions.")
    if play:
        require(re.search(r":usesCleartextTraffic\([^)]*\)=false", manifest),
                "Play build must disable cleartext traffic.")
        require(":networkSecurityConfig(" not in manifest,
                "Play build must not bundle a cleartext network security config.")
    else:
        policy = packaged_xml("networkSecurityConfig", "direct_server_network")
        require(re.findall(r"cleartextTrafficPermitted=(true|false)", policy) == ["true"],
                "Wrong cleartext policy for direct distribution.")

    app = "app.droppedneedle.mobile."
    decoder = "androidx.media3.decoder.ffmpeg."
    required = {
        # The 2.1 alpha 2 optimizer merged this composable into a playback class,
        # which ART rejected on signed-in cold starts. Check the shipped DEX.
        "app.otohari.listening.WeeklyPicksKt": {"WeeklyPicks"},
        app + "GoogleCastOptions": {"<init>"},
        decoder + "FfmpegLibrary": {"ffmpegGetVersion", "ffmpegHasDecoder", "ffmpegGetInputBufferPaddingSize"},
        decoder + "FfmpegAudioDecoder": {"growOutputBuffer", "ffmpegInitialize", "ffmpegDecode",
                                         "ffmpegGetChannelCount", "ffmpegGetSampleRate", "ffmpegReset", "ffmpegRelease"},
    }
    readelf = next(home.glob("ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-readelf"), None)
    require(readelf, "Install the Android NDK to check ELF alignment.")
    with ZipFile(apk) as archive:
        names = archive.namelist()
        require(("assets/PRIVACY-PLAY.md" in names) == play,
                "Privacy policy asset does not match the native distribution.")
        require(not any(n.startswith(("assets/public/", "assets/legacy/")) for n in names),
                "Unexpected legacy web or migration assets.")
        require("assets/capacitor.plugins.json" not in names,
                "Unexpected Capacitor plugin manifest.")
        # Prevent a stale or other-channel mapping from being kept with this APK.
        with mapping.open("rb") as symbols:
            map_id = re.search(rb"^# pg_map_id: ([0-9a-f]+)$", symbols.read(2048), re.MULTILINE)
        require(map_id, "Missing R8 mapping identifier.")
        dex_data = archive.read("classes.dex")
        require(b'~~R8{' in dex_data and b'"pg-map-id":"' + map_id[1] + b'"' in dex_data,
                "The supplied R8 mapping does not match this APK.")
        for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
            for library in ("ffmpegJNI", "avcodec", "avutil", "swresample"):
                name = f"lib/{abi}/lib{library}.so"
                require(name in names, f"Missing {name}.")
        for name in names:
            if not name.startswith(("lib/arm64-v8a/", "lib/x86_64/")) or not name.endswith(".so"):
                continue
            headers = subprocess.check_output([readelf, "-lW", "-"], input=archive.read(name)).decode()
            alignment = [int(line.split()[-1], 0) for line in headers.splitlines() if line.strip().startswith("LOAD ")]
            require(alignment and min(alignment) >= 16384, f"{name} lacks 16 KB load alignment.")

    # Inspect defined methods, not strings that might occur only in metadata.
    dex = subprocess.check_output([analyzer, "dex", "packages", "--defined-only", apk], text=True)
    for cls, methods in required.items():
        found = set(re.findall(r"^M\s+d\s+\d+\s+\d+\s+\d+\s+" + re.escape(cls) +
                               r" (?:\S+ )?([^\s(]+)\(", dex, re.MULTILINE))
        require(methods <= found, f"R8 removed or renamed {cls} methods: {sorted(methods - found)}")
    require(app + "GoogleCastOptions <init>()" in dex, "Missing default Cast constructor.")
    require(decoder + "FfmpegAudioDecoder java.nio.ByteBuffer growOutputBuffer("
            "androidx.media3.decoder.SimpleDecoderOutputBuffer,int)" in dex, "Incorrect JNI buffer callback signature.")
    if play:
        require("io.github.phillip9933.appupdater" not in dex, "Direct updater found in Play build.")
    print("Verified native Android distribution, network and backup policies, native alignment, Cast and ALAC.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("channel", choices=["direct", "play"])
    parser.add_argument("apk", type=Path)
    parser.add_argument("mapping", type=Path)
    args = parser.parse_args()
    inspect(args.apk, args.channel == "play", args.mapping)
