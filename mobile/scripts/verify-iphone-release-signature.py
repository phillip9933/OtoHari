"""Verify the exported IPA before uploading the same file to Apple."""

import plistlib
import subprocess
import sys
import tempfile
from pathlib import Path


APP_ID = "app.dnmusic.mobile"
SHARE_ID = APP_ID + ".ShareSong"
APP_GROUP = "group." + APP_ID
CARPLAY = "com.apple.developer.carplay-audio"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def signature(bundle, identifier, version, build):
    info = plistlib.loads((bundle / "Info.plist").read_bytes())
    require(info["CFBundleIdentifier"] == identifier, f"Unexpected bundle at {bundle.name}.")
    require(
        (info["CFBundleShortVersionString"], info["CFBundleVersion"]) == (version, build),
        f"{identifier} does not match version {version} build {build}.",
    )
    signed = subprocess.check_output(
        ["codesign", "--display", "--entitlements", "-", "--xml", bundle]
    )
    normalized = subprocess.run(
        ["plutil", "-convert", "xml1", "-o", "-", "-"],
        input=signed, stdout=subprocess.PIPE, check=True,
    )
    entitlements = plistlib.loads(normalized.stdout)
    require(APP_GROUP in entitlements.get("com.apple.security.application-groups", []),
            f"The final signed {identifier} is missing the shared App Group.")
    team = entitlements.get("com.apple.developer.team-identifier")
    require(team and entitlements.get("application-identifier") == f"{team}.{identifier}",
            f"The final signed {identifier} has an unexpected application identifier.")
    require(not entitlements.get("get-task-allow"), f"{identifier} is signed for debugging.")
    return entitlements, team


def verify(ipa, version, build):
    with tempfile.TemporaryDirectory(prefix="otohari-signed-") as directory:
        payload = Path(directory)
        subprocess.run(["ditto", "-x", "-k", ipa, payload], check=True)
        apps = list((payload / "Payload").glob("*.app"))
        require(len(apps) == 1, "Expected exactly one app in the exported IPA.")
        app = apps[0]
        subprocess.run(["codesign", "--verify", "--deep", "--strict", app], check=True)
        app_entitlements, app_team = signature(app, APP_ID, version, build)
        require(app_entitlements.get(CARPLAY) is True,
                "The final signed OtoHari app is missing CarPlay Audio.")

        share = app / "PlugIns" / "ShareSong.appex"
        share_entitlements, share_team = signature(share, SHARE_ID, version, build)
        require(share_team == app_team, "The app and Share Song must use the same signing team.")
        require(CARPLAY not in share_entitlements, "CarPlay Audio belongs only to the main app.")
        print(f"Verified signed {version} ({build}): CarPlay Audio and both App Group entitlements.")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("Usage: verify-iphone-release-signature.py IPA VERSION BUILD")
    verify(Path(sys.argv[1]), sys.argv[2], sys.argv[3])
