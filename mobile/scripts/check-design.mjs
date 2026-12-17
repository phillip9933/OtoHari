import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import postcss from 'postcss';
import { createServer } from 'vite';

// Load the same palette resolver as the app, including the DN values compiled by Vite.
const vite = await createServer({
	server: { middlewareMode: true, ws: false, watch: null },
	optimizeDeps: { noDiscovery: true },
	logLevel: 'error'
});
const { labels, asTheme, presets } = await vite
	.ssrLoadModule('/src/lib/appearance/theme.ts')
	.finally(() => vite.close());
const themes = [
	...Object.keys(labels)
		.filter((mode) => mode !== 'system')
		.map((mode) => asTheme({ mode })),
	...presets
];

function luminance(hex) {
	assert.match(hex, /^#[0-9a-f]{6}$/i);
	const [r, g, b] = hex
		.slice(1)
		.match(/../g)
		.map((pair) => {
			const c = parseInt(pair, 16) / 255;
			return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
		});
	return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast({ name, colors }, foreground, background, minimum = 4.5) {
	const a = luminance(colors[foreground]);
	const b = luminance(colors[background]);
	const ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
	assert.ok(
		ratio >= minimum,
		`${name} ${foreground} on ${background} is ${ratio.toFixed(3)}:1, needs ${minimum}:1`
	);
}

for (const theme of themes) {
	for (const background of ['bg', 'surface', 'raised']) {
		for (const foreground of ['text', 'muted', 'accent']) contrast(theme, foreground, background);
	}
	contrast(theme, 'on-accent', 'accent');
}

// Native phones use the neutral Light palette and signature lime actions.
// The shared preset and imported theme values retain their original colors.
const lightAction = JSON.parse(vite.config.define.__DN_WEB_PALETTES__).light['--dn-action'];
assert.equal(lightAction, '#b8ef64', 'Keep signature lime for Light actions');
const lightDesign = {
	name: 'Light design',
	colors: {
		bg: '#f8f7f3',
		surface: '#fffefa',
		raised: '#eae9e4',
		text: '#1b1b19',
		muted: '#585854',
		accent: '#252523',
		'on-accent': '#fffefa',
		line: '#d6d5cf',
		action: lightAction,
		'on-action': '#191917'
	}
};
contrast(lightDesign, 'on-action', 'action');
contrast(lightDesign, 'muted', 'action', 3);
for (const background of ['bg', 'surface', 'raised']) {
	for (const role of ['text', 'muted', 'accent']) contrast(lightDesign, role, background);
}
contrast(lightDesign, 'on-accent', 'accent');

// Native worktrees declare the five shared roles as positional Palette literals.
// Compare base presets independently of the native phone override.
const read = (path) => readFileSync(path, 'utf8');
const native = [
	'android/core/src/main/kotlin/app/otohari/core/DeviceTheme.kt',
	'ios/OtoHariCore/Sources/OtoHariCore/DeviceTheme.swift'
].filter(existsSync);
for (const path of native) {
	// A second Swift "case .light" in phonePalette would replace the original
	// preset in Object.fromEntries. Verify each of the two contracts independently.
	const [presets, phone] = read(path).split(/\b(?:fun|func)\s+phonePalette\(/);
	assert.ok(phone, path + ' must resolve phone colors');
	const light = phone.match(/(?:case\s+\.light:\s*return|ThemePreset\.Light\s*->)\s*Palette\(([^)]+)\)/);
	assert.ok(light, path + ' must supply a Light phone palette');
	const roles = ['bg', 'surface', 'text', 'muted', 'accent'];
	const values = Object.fromEntries(light[1].split(',').map((item, index) => {
		const [name, value] = item.trim().split(/\s*[:=]\s*/);
		const role = roles[index] ?? name.replace(/[A-Z]/g, (letter) => '-' + letter.toLowerCase());
		return [role, Number(value ?? name)];
	}));
	const target = Object.fromEntries(Object.entries(lightDesign.colors).map(([role, value]) => [
		role, parseInt(value.slice(1), 16)
	]));
	assert.deepEqual(values, target, path + ' must match all Light phone roles');
	const entries = [
		...presets.matchAll(/(?:case\s+\.(\w+):\s*return\s+|(\w+)\s*\(\s*)Palette\((0x[^)]+)\)/g)
	];
	const found = Object.fromEntries(
		entries.map(([, swift, kotlin, args]) => [
			(swift ?? kotlin).toLowerCase(),
			args
				.split(',')
				.slice(0, 5)
				.map((value) => Number(value.trim()))
		])
	);
	const expected = Object.fromEntries(
		themes.map(({ name, colors }) => [
			name.toLowerCase(),
			['bg', 'surface', 'text', 'muted', 'accent'].map((key) => parseInt(colors[key].slice(1), 16))
		])
	);
	assert.deepEqual(found, expected, path + ' must match the five shared theme roles');
}

// Check the shared web defaults. Individual layouts and overrides still need a rendered review.
const css = postcss.parse(read('src/app.css'));
function property(selector, name) {
	let value;
	css.walkRules((rule) => {
		if (rule.parent !== css || !rule.selectors.includes(selector)) return;
		rule.walkDecls(name, (declaration) => {
			value = declaration.value;
		});
	});
	assert.ok(value, 'Missing shared ' + selector + ' ' + name);
	return value;
}
for (const selector of [
	'.primary',
	'.secondary',
	'.icon-button',
	'.text-button',
	'.player-control'
]) {
	const height = property(selector, 'min-height');
	assert.ok(
		/^\d+px$/.test(height) && parseInt(height, 10) >= 44,
		selector + ' needs a 44px minimum touch height'
	);
}
assert.equal(property('.primary', 'background'), 'var(--dn-action)');
assert.equal(property('.primary', 'color'), 'var(--dn-action-content)');
assert.match(property('.primary', 'border'), /var\(--dn-action-edge\)/);
assert.match(property(':focus-visible', 'outline'), /var\(--dn-focus\)/);

const lime = read('brand/otohari-horizontal-lime.svg');
const black = read('brand/otohari-horizontal-black.svg');
assert.match(lime, /viewBox="160 220 1700 585"/);
assert.match(lime, /fill="#c8fb6c"/);
assert.equal(lime.replaceAll('#c8fb6c', '#000000'), black, 'Horizontal marks must share geometry');
const symbol = read('src/assets/otohari-symbol.svg');
assert.match(symbol, /viewBox="160 220 930 585"/);
assert.ok(
	lime.includes(symbol.match(/<g [^>]+>([\s\S]+?)<\/g>/)[1].trim()),
	'Use the same OH paths in both marks'
);

const file = '../design/palettes.js';
const data = themes.map(({ name, colors, corners }) => ({
	name,
	colors: name === 'Light' ? lightDesign.colors : colors,
	corners
}));
const output =
	'// Generated by pnpm design:update in mobile/.\nconst palettes = ' +
	JSON.stringify(data, null, 2) +
	';\n';
if (process.argv.includes('--write')) writeFileSync(file, output);
assert.ok(
	read(file) === output,
	'Preview palettes changed. Run pnpm design:update and review the diff.'
);
console.log(
	'Design passed for ' +
		themes.length +
		' themes, ' +
		native.length +
		' native palette files, shared web controls and 3 brand assets.'
);
