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
const project = cli('xcode').project(file('OtoHariNative.xcodeproj/project.pbxproj'));
project.parseSync();
const objects = project.hash.project.objects;
const targets = objects[project.hash.project.rootObject].targets;
const target = (name) => targets.find((key) => objects[key].name === name);
const normal = target('OtoHariNative');
const host = target('OtoHariNativeWidgets');
const widget = target('NowPlayingWidget');
const phase = (id, kind) => objects[id].buildPhases.map((key) => objects[key]).find((p) => p.isa === kind);
const pathFor = (id) => objects[id].path.replaceAll('"', '');
const paths = (id, kind) => phase(id, kind).files.map((key) => pathFor(objects[key].fileRef));

assert.deepEqual(paths(normal, 'PBXSourcesBuildPhase'), ['OtoHariNative.swift']);
assert.equal(phase(normal, 'PBXCopyFilesBuildPhase'), undefined);
assert.deepEqual(objects[normal].dependencies, []);
assert.equal(objects[objects[host].dependencies[0]].target, widget);
assert.equal(phase(host, 'PBXCopyFilesBuildPhase').dstSubfolderSpec, 13);
assert.deepEqual(paths(host, 'PBXCopyFilesBuildPhase'), ['NowPlayingWidget.appex']);
assert.deepEqual(paths(widget, 'PBXSourcesBuildPhase').sort(), [
    'Widget/NowPlayingWidget.swift', 'Widget/PlayerWidgetSnapshot.swift'
]);
assert.deepEqual(paths(widget, 'PBXResourcesBuildPhase'), ['Widget/PrivacyInfo.xcprivacy', 'Widget/Localizable.xcstrings']);
assert.deepEqual(paths(host, 'PBXSourcesBuildPhase').sort(), [
    'NativeWidget.swift', 'OtoHariNative.swift',
    'Widget/PlayerWidgetSnapshot.swift', 'Widget/WidgetPublishing.swift'
]);
for (const id of [host, normal, widget]) {
    for (const path of paths(id, 'PBXSourcesBuildPhase')) assert.ok(existsSync(file(path)), path);
    for (const key of objects[objects[id].buildConfigurationList].buildConfigurations) {
        const config = objects[key];
        assert.equal(pathFor(config.baseConfigurationReference), id === normal ? 'Native.xcconfig' : 'Widget.xcconfig');
        if (id === widget) {
            assert.equal(config.buildSettings.APPLICATION_EXTENSION_API_ONLY, 'YES');
            assert.equal(config.buildSettings.CODE_SIGN_ENTITLEMENTS.replaceAll('"', ''), 'Widget/Shared.entitlements');
            assert.equal(config.buildSettings.PRODUCT_BUNDLE_IDENTIFIER, '"$(DN_WIDGET_HOST_ID).NowPlayingWidget"');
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
