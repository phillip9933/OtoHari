"""Initialize OtoHari's release DEX entry points on a disposable Android emulator.

Run only with a trusted local native APK. Does not install the APK, start an
activity or read app data. Run separately from the signed-in upgrade journey.
"""

import argparse
import os
from pathlib import Path
import re
import shlex
import subprocess
from tempfile import TemporaryDirectory

# Merely resolving the class (initialize=false) misses the beta 3 VerifyError.
PROBE = """
public final class VerifyNative {
    public static void main(String[] names) {
        for (String name : names) {
            try {
                Class.forName(name, true, VerifyNative.class.getClassLoader());
                System.out.println("Verified " + name);
            } catch (LinkageError | ClassNotFoundException e) {
                System.err.println(name + " failed: " + e.getClass().getName());
                System.exit(1);
            }
        }
    }
}
"""
ENTRY_POINTS = ("app.otohari.listening.LibraryKt", "app.otohari.listening.ListeningActivity")


PLAYER_ENTRIES = ("app.otohari.playback.LibraryPlayer", "app.otohari.listening.PlayerKt",
                  "app.otohari.listening.SplitPlayerActionsKt", "app.otohari.listening.GridPlayerKt",
                  "app.otohari.listening.QueueKt", "app.otohari.listening.QueueFinderKt",
                  "app.otohari.listening.SoundMixPickerKt", "app.otohari.listening.SuggestionListKt",
                  "app.otohari.listening.ByEarKt", "app.otohari.listening.WeeklyPicksKt",
                  "app.otohari.listening.ArtistCatalogKt", "app.otohari.listening.AlbumVersionsKt")


DIRECT_ENTRIES = ("app.droppedneedle.mobile.MainActivity", "app.otohari.phone.DirectActivity",
                  "app.otohari.phone.DirectUpdatesKt", "app.otohari.phone.UpdateScreenKt",
                  "io.github.phillip9933.appupdater.UpdateManager")


def runtime_names(entries, mapping):
    # R8 can fold a whole Compose file into another class. Include every
    # surviving method owner as well as direct name translations.
    names = {entry: set() for entry in entries}
    owner = None
    with mapping.open(encoding="utf-8") as lines:
        for line in lines:
            if line.startswith("#"):
                continue
            if not line.startswith(" "):
                source, _, target = line.rstrip().removesuffix(":").partition(" -> ")
                owner = target
                if source in names:
                    names[source].add(owner)
            elif owner and ("app.otohari." in line or "io.github.phillip9933." in line):
                parts = line.partition("(")[0].split()
                source = parts[-1].rpartition(".")[0] if parts else ""
                if source in names:
                    names[source].add(owner)
    missing = [name for name, targets in names.items() if not targets]
    if missing:
        raise SystemExit("Missing release class or method owner for " + ", ".join(missing))
    targets = sorted(set().union(*names.values()))
    if any(not re.fullmatch(r"[a-zA-Z_$][a-zA-Z0-9_$.]*", name) for name in targets):
        raise SystemExit("Unexpected runtime class name")
    return targets


def verify(candidate: Path, serial: str, direct_updates: bool = False, player: bool = False, mapping=None) -> None:
    entries = ENTRY_POINTS
    if direct_updates:
        entries += DIRECT_ENTRIES
    if player:
        entries += PLAYER_ENTRIES
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise SystemExit("Specify a disposable emulator serial.")
    if mapping:
        entries = runtime_names(entries, mapping)
    sdk = Path(os.environ["ANDROID_HOME"])
    d8 = max((f for f in (sdk / "build-tools").glob("*/d8")
              if re.fullmatch(r"\d+\.\d+\.\d+", f.parent.name)),
             key=lambda f: tuple(map(int, f.parent.name.split("."))))
    adb = [sdk / "platform-tools/adb", "-s", serial]

    def shell(*args: str) -> str:
        result = subprocess.run([*adb, "shell", *args], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise SystemExit(result.stderr.strip() or "Android verifier did not complete.")
        return result.stdout.strip()

    if shell("getprop", "ro.kernel.qemu") != "1" or shell("id", "-u") != "2000":
        raise SystemExit("Use a non-root ADB connection to a disposable emulator.")
    with TemporaryDirectory() as directory:
        work = Path(directory)
        source = work / "VerifyNative.java"
        source.write_text(PROBE)
        subprocess.run(["javac", "--release", "11", source], check=True)
        subprocess.run([d8, "--min-api", "24", "--output", work, work / "VerifyNative.class"], check=True)
        remote = shell("mktemp", "-d", "/data/local/tmp/oh-art.XXXXXXXX")
        if not re.fullmatch(r"/data/local/tmp/oh-art\.[a-zA-Z0-9]+", remote):
            raise SystemExit("Unexpected temporary path from emulator.")
        probe, apk = remote + "/probe.dex", remote + "/candidate.apk"
        try:
            for local, target in [(work / "classes.dex", probe), (candidate.resolve(strict=True), apk)]:
                subprocess.run([*adb, "push", local, target], check=True, timeout=60)
            shell("chmod", "444", probe, apk)
            output = shell("CLASSPATH=" + probe + ":" + apk, "app_process", "/system/bin",
                           "VerifyNative", *(shlex.quote(e) for e in entries))
            for name in entries:
                if "Verified " + name not in output.splitlines():
                    raise SystemExit("ART did not initialize " + name)
            print(output)
        finally:
            shell("rm", "-f", probe, apk)
            shell("rmdir", remote)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--emulator", required=True)
    parser.add_argument("--direct-updates", action="store_true", help="Also load the direct phone updater and launcher")
    parser.add_argument("--player", action="store_true", help="Check the current player, split controls, play queue and discovery screens")
    parser.add_argument("--mapping", type=Path, help="Matching R8 mapping.txt for a minified release")
    args = parser.parse_args()
    verify(args.candidate, args.emulator, args.direct_updates, args.player, args.mapping)
