// Zero-dependency Apple project and Info.plist verification.
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

function decodeEntities(text) {
    return text.replace(/&(amp|lt|gt|quot|apos|#\d+|#x[0-9a-f]+);/gi, (_, entity) => {
        const lower = entity.toLowerCase();
        if (lower === 'amp') return '&';
        if (lower === 'lt') return '<';
        if (lower === 'gt') return '>';
        if (lower === 'quot') return '"';
        if (lower === 'apos') return "'";
        if (lower.startsWith('#x')) return String.fromCodePoint(parseInt(lower.slice(2), 16));
        return String.fromCodePoint(parseInt(lower.slice(1), 10));
    });
}

export function parsePlist(xml) {
    const cleaned = xml
        .replace(/<\?[\s\S]*?\?>/g, '')
        .replace(/<!DOCTYPE[\s\S]*?>/gi, '')
        .replace(/<!--[\s\S]*?-->/g, '');
    const tokens = [];
    const tagPattern = /<(\/?)([a-zA-Z]+)(?:\s[^>]*)?(\/?)>/g;
    let cursor = 0;
    for (const match of cleaned.matchAll(tagPattern)) {
        if (match.index > cursor) {
            const text = cleaned.slice(cursor, match.index);
            if (text.trim()) tokens.push({ type: 'text', value: decodeEntities(text) });
        }
        tokens.push({
            type: match[1] ? 'close' : match[3] ? 'self' : 'open',
            name: match[2],
            raw: match[0]
        });
        cursor = match.index + match[0].length;
    }
    let pos = 0;
    const peek = () => tokens[pos];
    const next = () => tokens[pos++];

    function readTextUntil(name) {
        let value = '';
        while (pos < tokens.length) {
            const tok = next();
            if (tok.type === 'close' && tok.name === name) return value;
            if (tok.type === 'text') value += tok.value;
            else throw new Error(`Unexpected token inside <${name}>: ${JSON.stringify(tok)}`);
        }
        throw new Error(`Unclosed <${name}>`);
    }

    function readValue() {
        const tok = next();
        if (!tok) throw new Error('Unexpected end of plist');
        if (tok.type === 'self') {
            if (tok.name === 'true') return true;
            if (tok.name === 'false') return false;
            if (tok.name === 'array') return [];
            if (tok.name === 'dict') return {};
            if (tok.name === 'string') return '';
            throw new Error(`Unsupported self-closing plist tag <${tok.name}/>`);
        }
        if (tok.type !== 'open') throw new Error(`Expected plist value tag, got ${JSON.stringify(tok)}`);
        if (tok.name === 'string') return readTextUntil('string');
        if (tok.name === 'integer') return parseInt(readTextUntil('integer').trim(), 10);
        if (tok.name === 'real') return Number(readTextUntil('real').trim());
        if (tok.name === 'array') {
            const items = [];
            while (peek() && !(peek().type === 'close' && peek().name === 'array')) {
                items.push(readValue());
            }
            const end = next();
            if (!end || end.type !== 'close' || end.name !== 'array') throw new Error('Unclosed <array>');
            return items;
        }
        if (tok.name === 'dict') {
            const obj = {};
            while (peek() && !(peek().type === 'close' && peek().name === 'dict')) {
                const keyTok = next();
                if (!keyTok || keyTok.type !== 'open' || keyTok.name !== 'key') {
                    throw new Error(`Expected <key> in <dict>, got ${JSON.stringify(keyTok)}`);
                }
                const key = readTextUntil('key');
                obj[key] = readValue();
            }
            const end = next();
            if (!end || end.type !== 'close' || end.name !== 'dict') throw new Error('Unclosed <dict>');
            return obj;
        }
        throw new Error(`Unsupported plist tag <${tok.name}>`);
    }

    while (peek() && peek().name === 'plist') next();
    return readValue();
}

export function parsePbxproj(source) {
    let i = 0;
    const len = source.length;

    function skipIgnored() {
        while (i < len) {
            const ch = source[i];
            if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n') {
                i += 1;
            } else if (ch === '/' && source[i + 1] === '/') {
                i += 2;
                while (i < len && source[i] !== '\n') i += 1;
            } else if (ch === '/' && source[i + 1] === '*') {
                const end = source.indexOf('*/', i + 2);
                if (end === -1) throw new Error('Unterminated block comment in pbxproj');
                i = end + 2;
            } else {
                break;
            }
        }
    }

    function readQuoted() {
        i += 1; // opening quote
        let out = '';
        while (i < len) {
            const ch = source[i++];
            if (ch === '"') return out;
            if (ch === '\\') {
                const esc = source[i++];
                if (esc === 'n') out += '\n';
                else if (esc === 'r') out += '\r';
                else if (esc === 't') out += '\t';
                else out += esc;
            } else {
                out += ch;
            }
        }
        throw new Error('Unterminated string in pbxproj');
    }

    function readAtom() {
        const start = i;
        while (i < len) {
            const ch = source[i];
            if (/\s|[={};,()"]/.test(ch)) break;
            if (ch === '/' && (source[i + 1] === '/' || source[i + 1] === '*')) break;
            i += 1;
        }
        if (i === start) throw new Error(`Unexpected token at ${i}: ${source.slice(i, i + 20)}`);
        return source.slice(start, i);
    }

    function readString() {
        skipIgnored();
        return source[i] === '"' ? readQuoted() : readAtom();
    }

    function readValue() {
        skipIgnored();
        const ch = source[i];
        if (ch === '{') {
            i += 1;
            const dict = {};
            while (true) {
                skipIgnored();
                if (source[i] === '}') {
                    i += 1;
                    return dict;
                }
                const key = readString();
                skipIgnored();
                if (source[i] !== '=') throw new Error(`Expected '=' after key ${key}`);
                i += 1;
                dict[key] = readValue();
                skipIgnored();
                if (source[i] === ';') i += 1;
            }
        }
        if (ch === '(') {
            i += 1;
            const list = [];
            while (true) {
                skipIgnored();
                if (source[i] === ')') {
                    i += 1;
                    return list;
                }
                list.push(readValue());
                skipIgnored();
                if (source[i] === ',') i += 1;
            }
        }
        return readString();
    }

    return readValue();
}

const file = (name) => fileURLToPath(new URL(name, import.meta.url));
const read = (name) => readFileSync(file(name), 'utf8');
const plist = (name) => parsePlist(read(name));

// Phone and Apple TV hosts allow opted-in local LAN HTTP via ATS NSAllowsLocalNetworking.
for (const fileName of ['Info.plist', 'WidgetHost-Info.plist', '../OtoHariTV/Info.plist']) {
    assert.deepEqual(plist(fileName).NSAppTransportSecurity, {
        NSAllowsLocalNetworking: true,
        NSExceptionDomains: Object.fromEntries(['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16']
            .map(range => [range, { NSExceptionAllowsInsecureHTTPLoads: true }]))
    });
}
const project = parsePbxproj(read('OtoHariNative.xcodeproj/project.pbxproj'));
const objects = project.objects;
const targets = objects[project.rootObject].targets;
const target = (name) => targets.find((key) => objects[key].name === name);
const normal = target('OtoHariNative');
const host = target('OtoHariNativeWidgets');
const widget = target('NowPlayingWidget');
const share = target('ShareSong');
const phase = (id, kind) => objects[id].buildPhases.map((key) => objects[key]).find((p) => p.isa === kind);
const pathFor = (id) => objects[id].path;
const paths = (id, kind) => phase(id, kind).files.map((key) => pathFor(objects[key].fileRef));

assert.deepEqual(paths(normal, 'PBXSourcesBuildPhase'), ['OtoHariNative.swift']);
assert.equal(phase(normal, 'PBXCopyFilesBuildPhase'), undefined);
assert.deepEqual(objects[normal].dependencies, []);
assert.equal(objects[objects[host].dependencies[0]].target, widget);
assert.equal(Number(phase(host, 'PBXCopyFilesBuildPhase').dstSubfolderSpec), 13);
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
            assert.equal(config.buildSettings.CODE_SIGN_ENTITLEMENTS, 'Widget/Shared.entitlements');
            assert.equal(config.buildSettings.PRODUCT_BUNDLE_IDENTIFIER, `$(DN_WIDGET_HOST_ID).${objects[id].name}`);
        } else {
            const scheme = read('OtoHariNative.xcodeproj/xcshareddata/xcschemes/' + objects[id].name + '.xcscheme');
            assert.ok(scheme.includes('BlueprintIdentifier="' + id + '"'));
        }
    }
}
const hostInfo = plist('WidgetHost-Info.plist');
assert.equal(hostInfo.NSSupportsLiveActivities, true);
// The card and expanded Island share in-place controls. Only the background is a deep link.
const activitySource = read('Widget/NowPlayingWidget.swift').split('struct PlaybackLiveActivityWidget: Widget')[1];
assert.match(activitySource, /Button\(intent: PlaybackCardIntent\(/);
assert.doesNotMatch(activitySource, /\bLink\s*\(|"play\.fill"|"pause\.fill"|"forward\.end\.fill"|"backward\.end\.fill"/);
for (const control of ['favorite', 'rating', 'shuffle', 'repeatMode']) {
    assert.ok(activitySource.includes('card.change(.' + control));
}
assert.match(read('Widget/PlayerWidgetSnapshot.swift'), /struct PlaybackCardIntent: LiveActivityIntent/);
assert.match(read('OtoHariNative.swift'), /PlaybackCardIntent\.dispatch =/);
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
