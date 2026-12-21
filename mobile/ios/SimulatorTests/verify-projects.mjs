// Local preflight with the mobile checkout's existing Node dependencies. No SDK or signing required.
import '../OtoHariNative/verify-widget.mjs';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const listening = new URL('../OtoHariCore/Sources/OtoHariListening/', import.meta.url);
const glyphs = readdirSync(new URL('Navigation.xcassets/', listening)).filter(name => name.endsWith('.imageset'));
assert.ok(glyphs.includes('oh_symbol.imageset') && glyphs.includes('oh_menu.imageset'));
for (const entry of glyphs) {
    const name = entry.slice(0, -'.imageset'.length);
    const png = readFileSync(new URL('NavigationPNG/' + name + '_template.png', listening));
    assert.equal(png.toString('ascii', 1, 4), 'PNG', name);
    assert.equal(png.readUInt32BE(16), name === 'oh_symbol' ? 216 : 96, name);
    assert.equal(png[25], 6, name + ' template needs alpha');
}

const require = createRequire(import.meta.url);
const cli = createRequire(require.resolve('@capacitor/cli/package.json'));
for (const [name, platform] of [['OtoHariNative', 'iphonesimulator'], ['OtoHariTV', 'appletvsimulator']]) {
    const file = path => fileURLToPath(new URL('../' + name + '/' + path, import.meta.url));
    const bundle = name + '.xcodeproj/';
    const project = cli('xcode').project(file(bundle + 'project.pbxproj'));
    project.parseSync();
    const { objects, rootObject } = project.hash.project;
    const targets = objects[rootObject].targets;
    const app = targets.find(id => objects[id].name === name);
    const tests = targets.find(id => objects[id].name === 'ListeningJourneys');
    assert.ok(app && tests, name);
    assert.ok(objects[tests].dependencies.some(id => objects[id].target === app), name);
    const resources = objects[app].buildPhases.map(id => objects[id]).find(p => p.isa === 'PBXResourcesBuildPhase');
    const bundled = resources.files.map(id => objects[objects[id].fileRef].path.replaceAll('"', ''));
    for (const path of ['PrivacyInfo.xcprivacy', 'Assets.xcassets']) {
        assert.ok(bundled.includes(path) && existsSync(file(path)), name + ' needs ' + path);
    }
    const info = cli('plist').parse(readFileSync(file('Info.plist'), 'utf8'));
    assert.equal(info.ITSAppUsesNonExemptEncryption, false);
    assert.equal(info.AVInitialRouteSharingPolicy, 'LongFormAudio');
    const catalog = platform === 'iphonesimulator' ? 'AppIcon.appiconset' : 'AppIcon.brandassets';
    const checkAssets = dir => {
        const entry = JSON.parse(readFileSync(file(dir + '/Contents.json'), 'utf8'));
        for (const asset of [...entry.images ?? [], ...entry.layers ?? [], ...entry.assets ?? []]) {
            const resource = dir + '/' + asset.filename;
            assert.ok(existsSync(file(resource)), resource);
            if (resource.endsWith('.imagestacklayer')) checkAssets(resource + '/Content.imageset');
            else if (!resource.endsWith('.png')) checkAssets(resource);
        }
    };
    checkAssets('Assets.xcassets/' + catalog);
    if (name === 'OtoHariNative') {
        const config = readFileSync(file('Native.xcconfig'), 'utf8');
        const icons = config.match(/^ASSETCATALOG_COMPILER_ALTERNATE_APPICON_NAMES = (.+)$/m)?.[1].trim().split(/\s+/);
        assert.deepEqual(icons, ['OHSnow', 'OHOcean', 'OHHoney', 'OHCoral', 'OHIris', 'OHMint', 'OHRose']);
        for (const icon of icons) checkAssets('Assets.xcassets/' + icon + '.appiconset');
    }
    const products = objects[app].packageProductDependencies.map(id => objects[id].productName);
    for (const product of ['OtoHariCore', 'OtoHariListening', 'OtoHariPlayback']) {
        assert.ok(products.includes(product), name + ' needs ' + product);
    }
    for (const [target, source] of [[app, name + '.swift'], [tests, '../SimulatorTests/ListeningJourney.swift']]) {
        const phase = objects[target].buildPhases.map(id => objects[id]).find(p => p.isa === 'PBXSourcesBuildPhase');
        assert.ok(phase.files.some(id => objects[objects[id].fileRef].path === source) && existsSync(file(source)), source);
    }
    const configs = objects[objects[tests].buildConfigurationList].buildConfigurations.map(id => objects[id]);
    assert.deepEqual(configs.map(c => c.name).sort(), ['Debug', 'Release']);
    for (const config of configs) {
        assert.equal(config.buildSettings.TEST_TARGET_NAME, name);
        assert.equal(config.buildSettings.SUPPORTED_PLATFORMS.replaceAll('"', ''), platform);
    }
    const scheme = readFileSync(file(bundle + 'xcshareddata/xcschemes/' + name + '.xcscheme'), 'utf8');
    const enabled = scheme.match(/<TestableReference\s+skipped="NO">[\s\S]*?<\/TestableReference>/g) ?? [];
    assert.ok(enabled.some(block => block.includes('BlueprintIdentifier="' + tests + '"')), name);
    console.log('Verified ' + name + ' app, shared package products and ListeningJourneys test target.');
}
