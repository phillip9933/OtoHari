"""Exercise distribution checks without signing credentials or an Apple SDK."""
from datetime import datetime
from pathlib import Path
import plistlib
import runpy
import unittest
from tempfile import TemporaryDirectory

verify = runpy.run_path(str(Path(__file__).with_name("verify-signed.py")))
check = verify["check_distribution"]


class DistributionTests(unittest.TestCase):
    def setUp(self):
        self.info = {"CFBundleShortVersionString": "2.0", "CFBundleVersion": "91"}
        self.profile = {"ExpirationDate": datetime(2099, 1, 1), "Entitlements": {}}

    def validate(self, identifier="app.dnmusic.mobile", signed=None):
        check(identifier, self.info, signed or {}, self.profile, ("2.0", "91"))

    def test_host_and_widget_must_match(self):
        self.validate()
        self.validate("app.dnmusic.mobile.NowPlayingWidget")
        self.validate("app.dnmusic.mobile.ShareSong")
        with self.assertRaises(SystemExit):
            self.validate("app.otohari.phone")
        self.info["CFBundleVersion"] = "90"
        with self.assertRaises(SystemExit):
            self.validate("app.dnmusic.mobile.NowPlayingWidget")

    def test_device_enterprise_or_expired_profile(self):
        for key, value in (("ProvisionedDevices", []), ("ProvisionsAllDevices", True),
                           ("ExpirationDate", datetime(2020, 1, 1))):
            with self.subTest(key=key), self.assertRaises(SystemExit):
                self.profile[key] = value
                self.validate()
            del self.profile[key]

    def test_debug_entitlement_on_either_side(self):
        debug = {"get-task-allow": True}
        with self.assertRaises(SystemExit):
            self.validate(signed=debug)
        self.profile["Entitlements"] = debug
        with self.assertRaises(SystemExit):
            self.validate()

    def test_package_matches_shipping_host(self):
        root = Path(__file__).parent
        identifier = "app.dnmusic.mobile"
        info = plistlib.loads((root / "WidgetHost-Info.plist").read_bytes()
                              .replace(b"$(DN_WIDGET_HOST_ID)", identifier.encode())
                              .replace(b"$(PRODUCT_BUNDLE_IDENTIFIER)", identifier.encode()))
        privacy = plistlib.loads((root / "PrivacyInfo.xcprivacy").read_bytes())
        info.update(CFBundleIdentifier=identifier, CFBundleDisplayName="OtoHari",
                    NSLocalNetworkUsageDescription="Connect to DN",
                    CFBundleIcons={"CFBundlePrimaryIcon": {"CFBundleIconFiles": ["AppIcon"]}})
        validate = verify["check_package"]
        validate(info, privacy, True, "group." + identifier)
        for key, value in (("CFBundleDisplayName", "OtoHari Native"), ("UIApplicationSceneManifest", {}),
                           ("BGTaskSchedulerPermittedIdentifiers", ["app.otohari.phone.downloads"]),
                           ("CFBundleURLTypes", []), ("NSCameraUsageDescription", ""), ("CFBundleIcons", {})):
            with self.subTest(key=key), self.assertRaises(SystemExit):
                validate({**info, key: value}, privacy, True, "group." + identifier)
        widget = plistlib.loads((root / "Widget/Info.plist").read_bytes())
        manifest = plistlib.loads((root / "Widget/PrivacyInfo.xcprivacy").read_bytes())
        validate(widget, manifest, False, "group." + identifier)
        with self.assertRaises(SystemExit):
            validate(widget, {}, False, "group." + identifier)

    def test_share_song_entry_point_and_activation(self):
        root = Path(__file__).parent / "ShareSong"
        info = plistlib.loads((root / "Info.plist").read_bytes()
                              .replace(b"$(PRODUCT_BUNDLE_IDENTIFIER)", b"app.dnmusic.mobile.ShareSong")
                              .replace(b"$(PRODUCT_MODULE_NAME)", b"ShareSong"))
        privacy = plistlib.loads((root / "PrivacyInfo.xcprivacy").read_bytes())
        def validate(extension):
            verify["check_package"]({**info, "NSExtension": extension}, privacy, False, "group.app.dnmusic.mobile")
        ext = info["NSExtension"]
        validate(ext)
        with self.assertRaises(SystemExit):
            validate({**ext, "NSExtensionPrincipalClass": "ShareSong.WrongController"})
        for key in ("NSExtensionActivationSupportsText", "NSExtensionActivationSupportsWebURLWithMaxCount"):
            rule = ext["NSExtensionAttributes"]["NSExtensionActivationRule"].copy()
            rule.pop(key)
            with self.subTest(missing=key), self.assertRaises(SystemExit):
                validate({**ext, "NSExtensionAttributes": {"NSExtensionActivationRule": rule}})

    def test_native_hosts_restore_the_shipping_scene_without_the_web_storyboard(self):
        root = Path(__file__).parent
        # Both 1.8 scene manifests registered this name. The native-only CI archive omits the Capacitor target.
        for filename in ("Info.plist", "WidgetHost-Info.plist"):
            current = plistlib.loads((root / filename).read_bytes())
            for key in ("UIApplicationSceneManifest", "UIApplicationSceneManifest~ipad"):
                with self.subTest(host=filename, manifest=key):
                    role = "UIWindowSceneSessionRoleApplication"
                    name = "Default Configuration"
                    scene, = current[key]["UISceneConfigurations"][role]
                    self.assertEqual(scene["UISceneConfigurationName"], name)
                    self.assertEqual(scene["UISceneDelegateClassName"], "$(PRODUCT_MODULE_NAME).RestoredPhoneSceneDelegate")
                    self.assertNotIn("UISceneStoryboardFile", scene)

    def test_resource_identifiers_must_be_distinct_from_host_and_each_other(self):
        with TemporaryDirectory() as root:
            app = Path(root)
            def put(name, identifier):
                bundle = app / f"OtoHariCore_{name}.bundle"
                bundle.mkdir(exist_ok=True)
                (bundle / "Info.plist").write_bytes(plistlib.dumps({"CFBundleIdentifier": identifier}))
            host = "app.dnmusic.mobile"
            put("OtoHariListening", host)
            put("OtoHariMigration", "migration.resources")
            with self.assertRaises(SystemExit):
                verify["check_resource_ids"](app, host)
            put("OtoHariListening", "migration.resources")
            with self.assertRaises(SystemExit):
                verify["check_resource_ids"](app, host)
            put("OtoHariListening", "listening.resources")
            verify["check_resource_ids"](app, host)

    def test_packaged_navigation_requires_actual_templates(self):
        with TemporaryDirectory() as root:
            app = Path(root)
            resources = app / "OtoHariCore_OtoHariListening.bundle"
            resources.mkdir()
            (resources / "Assets.car").touch()
            with self.assertRaises(SystemExit):
                verify["check_navigation"](app)
            source = Path(__file__).resolve().parents[1] / "OtoHariCore/Sources/OtoHariListening/NavigationPNG"
            for file in source.glob("*.png"):
                (resources / file.name).write_bytes(file.read_bytes())
            verify["check_navigation"](app)
            (resources / "oh_menu_template.png").write_bytes(b"")
            with self.assertRaises(SystemExit):
                verify["check_navigation"](app)

    def test_carplay_host_only(self):
        check_roles = verify["check"]
        host = {verify["CAR"]: True}
        check_roles(host, True, None)
        with self.assertRaises(SystemExit):
            check_roles(host, False, None)
        with self.assertRaises(SystemExit):
            check_roles({}, True, None)


if __name__ == "__main__":
    unittest.main()
