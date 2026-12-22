// Run from the mobile checkout with the existing Capacitor development dependencies.
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const cli = createRequire(require.resolve('@capacitor/cli/package.json'));
const file = (name) => fileURLToPath(new URL(name, import.meta.url));
const read = (name) => readFileSync(file(name), 'utf8');
const plist = (name) => cli('plist').parse(read(name));
// Phone and Apple TV hosts allow opted-in local LAN HTTP via ATS NSAllowsLocalNetworking.
for (const fileName of ['Info.plist', 'WidgetHost-Info.plist', '../OtoHariTV/Info.plist']) {
    assert.deepEqual(plist(fileName).NSAppTransportSecurity, {
        NSAllowsLocalNetworking: true,
        NSExceptionDomains: Object.fromEntries(['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16']
            .map(range => [range, { NSExceptionAllowsInsecureHTTPLoads: true }]))
    });
}
const project = cli('xcode').project(file('OtoHariNative.xcodeproj/project.pbxproj'));
project.parseSync();
const objects = project.hash.project.objects;
const targets = objects[project.hash.project.rootObject].targets;
const target = (name) => targets.find((key) => objects[key].name === name);
const normal = target('OtoHariNative');
const host = target('OtoHariNativeWidgets');
const widget = target('NowPlayingWidget');
const share = target('ShareSong');
const phase = (id, kind) => objects[id].buildPhases.map((key) => objects[key]).find((p) => p.isa === kind);
const pathFor = (id) => objects[id].path.replaceAll('"', '');
const paths = (id, kind) => phase(id, kind).files.map((key) => pathFor(objects[key].fileRef));

assert.deepEqual(paths(normal, 'PBXSourcesBuildPhase'), ['OtoHariNative.swift']);
assert.equal(phase(normal, 'PBXCopyFilesBuildPhase'), undefined);
assert.deepEqual(objects[normal].dependencies, []);
assert.equal(objects[objects[host].dependencies[0]].target, widget);
assert.equal(phase(host, 'PBXCopyFilesBuildPhase').dstSubfolderSpec, 13);
assert.deepEqual(paths(host, 'PBXCopyFilesBuildPhase'), ['NowPlayingWidget.appex', 'ShareSong.appex']);
assert.deepEqual(paths(widget, 'PBXSourcesBuildPhase').sort(), [
    'Widget/NowPlayingWidget.swift', 'Widget/PlayerWidgetSnapshot.swift'
]);
assert.deepEqual(paths(widget, 'PBXResourcesBuildPhase'), ['Widget/PrivacyInfo.xcprivacy', 'Widget/Localizable.xcstrings']);
assert.deepEqual(paths(host, 'PBXSourcesBuildPhase').sort(), [
    'NativeWidget.swift', 'OtoHariNative.swift',
    'Widget/PlayerWidgetSnapshot.swift', 'Widget/WidgetPublishing.swift'
]);
assert.deepEqual(objects[host].dependencies.map(key => objects[key].target), [widget, share]);
assert.deepEqual(paths(share, 'PBXSourcesBuildPhase'), [
    'ShareSong/ShareSongViewController.swift', '../OtoHariCore/Sources/OtoHariCore/SharedSongInbox.swift',
    '../OtoHariCore/Sources/OtoHariCore/SongLink.swift'
]);
assert.deepEqual(paths(share, 'PBXResourcesBuildPhase'), ['ShareSong/PrivacyInfo.xcprivacy', 'ShareSong/Localizable.xcstrings']);
for (const extension of ['Widget', 'ShareSong']) {
    const { sourceLanguage, strings } = JSON.parse(read(extension + '/Localizable.xcstrings'));
    assert.equal(sourceLanguage, 'en');
    if (extension === 'ShareSong') {
        const keys = Array.from(read('ShareSong/ShareSongViewController.swift')
            .matchAll(/String\(localized: "([^"]+)"\)/g), m => m[1]);
        assert.deepEqual(keys.sort(), Object.keys(strings).sort());
    }
    for (const [key, entry] of Object.entries(strings)) {
        for (const locale of ['de', 'es', 'fr', 'it', 'ja']) {
            const unit = entry.localizations[locale]?.stringUnit;
            assert.equal(unit?.state, 'translated', extension + ' ' + key + ' ' + locale);
            assert.ok(unit.value.trim());
        }
    }
}
assert.equal(plist('ShareSong/Info.plist').NSExtension.NSExtensionPointIdentifier, 'com.apple.share-services');
assert.equal(plist('ShareSong/PrivacyInfo.xcprivacy').NSPrivacyTracking, false);
for (const id of [host, normal, widget, share]) {
    for (const path of paths(id, 'PBXSourcesBuildPhase')) assert.ok(existsSync(file(path)), path);
    for (const key of objects[objects[id].buildConfigurationList].buildConfigurations) {
        const config = objects[key];
        assert.equal(pathFor(config.baseConfigurationReference), id === normal ? 'Native.xcconfig' : 'Widget.xcconfig');
        if (id === widget || id === share) {
            assert.equal(config.buildSettings.APPLICATION_EXTENSION_API_ONLY, 'YES');
            assert.equal(config.buildSettings.CODE_SIGN_ENTITLEMENTS.replaceAll('"', ''), 'Widget/Shared.entitlements');
            assert.equal(config.buildSettings.PRODUCT_BUNDLE_IDENTIFIER, `"$(DN_WIDGET_HOST_ID).${objects[id].name}"`);
        } else {
            const scheme = read('OtoHariNative.xcodeproj/xcshareddata/xcschemes/' + objects[id].name + '.xcscheme');
            assert.ok(scheme.includes('BlueprintIdentifier="' + id + '"'));
        }
    }
}
const hostInfo = plist('WidgetHost-Info.plist');
assert.deepEqual(hostInfo.CFBundleURLTypes, [{ CFBundleURLSchemes: ['$(DN_WIDGET_HOST_ID).widgets'] }]);
delete hostInfo.CFBundleURLTypes;
assert.deepEqual(hostInfo, plist('Info.plist'));
const options = read('Widget.xcconfig');
assert.match(options, /^SWIFT_ACTIVE_COMPILATION_CONDITIONS = .*DN_PLAYER_WIDGET$/m);
assert.match(options, /^PRODUCT_BUNDLE_IDENTIFIER = \$\(DN_WIDGET_HOST_ID\)$/m);
assert.match(options, /^DN_WIDGET_HOST_ID = app\.otohari\.phone$/m);
const car = 'com.apple.developer.carplay-audio';
const group = 'com.apple.security.application-groups';
for (const [id, config, entitlement] of [[normal, 'Native', 'CarPlayAudio'], [host, 'Widget', 'WidgetHost']]) {
    assert.deepEqual(paths(id, 'PBXResourcesBuildPhase'), ['Assets.xcassets', 'PrivacyInfo.xcprivacy']);
    assert.ok(read(config + '.xcconfig').includes('CODE_SIGN_ENTITLEMENTS = ' + entitlement + '.entitlements'));
    assert.equal(plist(entitlement + '.entitlements')[car], true);
}
assert.equal(hostInfo.AVInitialRouteSharingPolicy, 'LongFormAudio');
assert.equal(hostInfo.ITSAppUsesNonExemptEncryption, false);
assert.equal(hostInfo.UIApplicationSceneManifest.UISceneConfigurations.CPTemplateApplicationSceneSessionRoleApplication[0]
    .UISceneDelegateClassName, '$(PRODUCT_MODULE_NAME).CarPlaySceneDelegate');
assert.equal(plist('Widget/Shared.entitlements')[car], undefined);
for (const path of ['WidgetHost.entitlements', 'Widget/Shared.entitlements'])
    assert.deepEqual(plist(path)[group], ['group.$(DN_WIDGET_HOST_ID)']);
console.log('Verified CarPlay on both hosts, widget isolation, App Group and native resources.');
