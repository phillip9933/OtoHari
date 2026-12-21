"""Check an exported native iPhone .app on macOS, without uploading anything."""
import argparse
from datetime import datetime, timezone
import plistlib
import subprocess
from pathlib import Path

CAR = "com.apple.developer.carplay-audio"
GROUPS = "com.apple.security.application-groups"


def require(condition, reason):
    if not condition:
        raise SystemExit(reason)


def check(values, host, group):
    if host:
        require(values.get(CAR) is True, "Missing CarPlay Audio on the phone host or its profile.")
    else:
        require(CAR not in values, "CarPlay Audio must not be present on the widget.")
    if group:
        require(group in values.get(GROUPS, []), "Missing shared widget group on the signature or profile.")


def check_distribution(identifier, info, signed, profile, expected):
    require(identifier in ("app.dnmusic.mobile", "app.dnmusic.mobile.NowPlayingWidget", "app.dnmusic.mobile.ShareSong"),
            "Use the existing OtoHari app ID for distribution, never the USB preview ID.")
    require((info.get("CFBundleShortVersionString"), info.get("CFBundleVersion")) == tuple(expected),
            "Unexpected marketing version or build number.")
    require("ProvisionedDevices" not in profile and not profile.get("ProvisionsAllDevices"),
            "Device or enterprise profile cannot be used for TestFlight.")
    expires = profile.get("ExpirationDate")
    require(isinstance(expires, datetime) and expires.replace(tzinfo=timezone.utc) > datetime.now(timezone.utc),
            "Missing or expired distribution profile.")
    for values in (signed, profile["Entitlements"]):
        require(not values.get("get-task-allow"), "Debugging must be disabled for distribution.")


def check_package(info, privacy, host, group):
    share = not host and info.get("CFBundleIdentifier", "").endswith(".ShareSong")
    require(privacy.get("NSPrivacyTracking") is False and
            (privacy.get("NSPrivacyAccessedAPITypes") or (share and privacy.get("NSPrivacyAccessedAPITypes") == [])),
            "Missing native privacy declarations.")
    require(info.get("CFBundleDisplayName") == "OtoHari", "Replace the preview display name before distribution.")
    if share:
        extension = info.get("NSExtension", {})
        require(extension.get("NSExtensionPointIdentifier") == "com.apple.share-services" and
                extension.get("NSExtensionPrincipalClass") == "ShareSong.ShareSongViewController",
                "Expected the song sharing extension and its entry point.")
        rule = extension.get("NSExtensionAttributes", {}).get("NSExtensionActivationRule")
        require(isinstance(rule, dict) and rule.get("NSExtensionActivationSupportsText") is True and
                rule.get("NSExtensionActivationSupportsWebURLWithMaxCount") == 1,
                "Share Song must accept text and single web links.")
        return
    if not host:
        require(info.get("NSExtension", {}).get("NSExtensionPointIdentifier") == "com.apple.widgetkit-extension",
                "Expected the Now Playing widget extension.")
        return
    require(info.get("CFBundleIcons", {}).get("CFBundlePrimaryIcon", {}).get("CFBundleIconFiles"),
            "Missing packaged app icon.")
    require(info.get("NSCameraUsageDescription") and info.get("NSLocalNetworkUsageDescription"),
            "Missing camera or local network explanation.")
    require({"audio", "processing"}.issubset(info.get("UIBackgroundModes", [])) and
            info["CFBundleIdentifier"] + ".downloads" in info.get("BGTaskSchedulerPermittedIdentifiers", []),
            "Background downloads or audio are not configured for this app ID.")
    require(info.get("AVInitialRouteSharingPolicy") == "LongFormAudio" and
            info.get("ITSAppUsesNonExemptEncryption") is False, "Unexpected audio or encryption metadata.")
    roles = info.get("UIApplicationSceneManifest", {}).get("UISceneConfigurations", {})
    require(any(scene.get("UISceneDelegateClassName", "").endswith(".CarPlaySceneDelegate")
                for scene in roles.get("CPTemplateApplicationSceneSessionRoleApplication", [])),
            "Missing CarPlay scene delegate.")
    for key in ("UIApplicationSceneManifest", "UIApplicationSceneManifest~ipad"):
        windows = info.get(key, {}).get("UISceneConfigurations", {}).get("UIWindowSceneSessionRoleApplication", [])
        require(any(scene.get("UISceneConfigurationName") == "Default Configuration"
                    and scene.get("UISceneDelegateClassName", "").endswith(".RestoredPhoneSceneDelegate")
                    and "UISceneStoryboardFile" not in scene for scene in windows),
                "Missing native window for restored 1.8 sessions in " + key)
    if group:
        require(any(info["CFBundleIdentifier"] + ".widgets" in entry.get("CFBundleURLSchemes", [])
                    for entry in info.get("CFBundleURLTypes", [])), "Widget URL scheme does not match the host.")


def check_resource_ids(app, identifier):
    identifiers = {identifier.casefold()}
    for name in ("OtoHariListening", "OtoHariMigration"):
        manifest = app / f"OtoHariCore_{name}.bundle" / "Info.plist"
        require(manifest.is_file(), f"Missing {name} resource bundle.")
        bundle_id = plistlib.loads(manifest.read_bytes()).get("CFBundleIdentifier", "").casefold()
        require(bundle_id and bundle_id not in identifiers, f"Missing or duplicate {name} bundle identifier.")
        identifiers.add(bundle_id)


def check_navigation(app):
    # Test the exported package, independently of what exists in the checkout.
    resources = app / "OtoHariCore_OtoHariListening.bundle"
    for glyph in ("symbol", "menu", "house", "library_big", "search", "compass", "list_checks", "play"):
        asset = resources / f"oh_{glyph}_template.png"
        require(asset.is_file() and asset.stat().st_size > 0, f"Missing navigation template {asset.name}.")


def inspect(bundle, identifier, host, group, distribution):
    info = plistlib.loads((bundle / "Info.plist").read_bytes())
    require(info.get("CFBundleIdentifier") == identifier, "Unexpected bundle identifier.")
    signed = plistlib.loads(subprocess.check_output(
        ["codesign", "--display", "--entitlements", "-", "--xml", bundle]))
    provision = plistlib.loads(subprocess.check_output(
        ["security", "cms", "-D", "-i", bundle / "embedded.mobileprovision"]))
    if distribution:
        check_distribution(identifier, info, signed, provision, distribution)
        manifest = bundle / "PrivacyInfo.xcprivacy"
        require(manifest.is_file(), "Missing packaged privacy manifest.")
        check_package(info, plistlib.loads(manifest.read_bytes()), host, group)
    profile = provision["Entitlements"]
    team = signed.get("com.apple.developer.team-identifier")
    require(team and team == profile.get("com.apple.developer.team-identifier"), "Team mismatch.")
    for values in (signed, profile):
        require(values.get("application-identifier") == f"{team}.{identifier}", "App ID mismatch.")
        check(values, host, group)
    return team


def verify(app, identifier, widget, distribution=None):
    subprocess.run(["codesign", "--verify", "--deep", "--strict", app], check=True)
    extension = app / "PlugIns" / "NowPlayingWidget.appex"
    require(extension.is_dir() == widget, "Unexpected widget configuration. Use --widget for the widget host.")
    share = app / "PlugIns" / "ShareSong.appex"
    require(share.is_dir() == widget, "Unexpected ShareSong configuration.")
    require(not distribution or widget, "TestFlight requires the OtoHariNativeWidgets host.")
    group = "group." + identifier if widget else None
    check_resource_ids(app, identifier)
    check_navigation(app)
    team = inspect(app, identifier, True, group, distribution)
    if widget:
        require(inspect(share, identifier + ".ShareSong", False, group, distribution) == team, "ShareSong team mismatch.")
        require(inspect(extension, identifier + ".NowPlayingWidget", False, group, distribution) == team, "Widget team mismatch.")
    print("CarPlay Audio verified on the signed phone host and provisioning profile.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", type=Path)
    parser.add_argument("--identifier", default="app.otohari.phone")
    parser.add_argument("--widget", action="store_true")
    parser.add_argument("--distribution", nargs=2, metavar=("VERSION", "BUILD"),
                        help="Also check TestFlight identity, profile, versions and packaged privacy files.")
    args = parser.parse_args()
    verify(args.app, args.identifier, args.widget, args.distribution)
