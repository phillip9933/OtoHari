import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const mobileFile = (path) => fileURLToPath(new URL('../' + path, import.meta.url));
const read = (path) => readFileSync(mobileFile(path), 'utf8');

const themes = [
	{
		name: 'Dark',
		corners: 12,
		colors: {
			bg: '#090e0b',
			surface: '#121913',
			raised: '#263128',
			text: '#f3f5ef',
			muted: '#bac9b8',
			accent: '#b8ef64',
			'on-accent': '#121a12',
			line: '#4d604d'
		}
	},
	{
		name: 'Light',
		corners: 12,
		colors: {
			bg: '#f6f3e8',
			surface: '#fffdf5',
			raised: '#e7eddf',
			text: '#0e2e1d',
			muted: '#3f5649',
			accent: '#1e6a38',
			'on-accent': '#fffdf5',
			line: '#9fb49c'
		}
	},
	{
		name: 'Midnight',
		corners: 12,
		colors: {
			bg: '#090e0b',
			surface: '#0b0f0c',
			raised: '#2c3a2f',
			text: '#f3f5ef',
			muted: '#a9b8a8',
			accent: '#b8ef64',
			'on-accent': '#121a12',
			line: '#4d604d'
		}
	},
	{
		name: 'Studio',
		corners: 12,
		colors: {
			bg: '#131c20',
			surface: '#1b272c',
			raised: '#26373e',
			text: '#f3f6f1',
			muted: '#adbfbd',
			accent: '#b5ebc5',
			'on-accent': '#11251b',
			line: '#52645f'
		}
	},
	{
		name: 'Paper',
		corners: 6,
		colors: {
			bg: '#f8f5ed',
			surface: '#fffdf6',
			raised: '#eee9dc',
			text: '#201e19',
			muted: '#615c51',
			accent: '#754020',
			'on-accent': '#fffaee',
			line: '#a89d89'
		}
	},
	{
		name: 'Ocean',
		corners: 12,
		colors: {
			bg: '#0c1522',
			surface: '#142437',
			raised: '#1e344b',
			text: '#ecf7ff',
			muted: '#aabbcf',
			accent: '#8bdaf9',
			'on-accent': '#092333',
			line: '#657f95'
		}
	},
	{
		name: 'Dusk',
		corners: 12,
		colors: {
			bg: '#1c141f',
			surface: '#2a2030',
			raised: '#392b42',
			text: '#fff3f8',
			muted: '#c7b4c9',
			accent: '#ffba9e',
			'on-accent': '#341d24',
			line: '#8a728d'
		}
	}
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
		action: '#b8ef64',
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
const native = [
	'android/core/src/main/kotlin/app/otohari/core/DeviceTheme.kt',
	'ios/OtoHariCore/Sources/OtoHariCore/DeviceTheme.swift'
].filter((path) => existsSync(mobileFile(path)));
assert.ok(native.length > 0, 'Expected at least one native DeviceTheme file');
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

const lime = read('brand/otohari-horizontal-lime.svg');
const black = read('brand/otohari-horizontal-black.svg');
assert.match(lime, /viewBox="160 220 1700 585"/);
assert.match(lime, /fill="#c8fb6c"/);
assert.equal(lime.replaceAll('#c8fb6c', '#000000'), black, 'Horizontal marks must share geometry');
const symbol = read('brand/otohari-symbol.svg');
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
	'// Generated by node mobile/scripts/check-design.mjs --write.\nconst palettes = ' +
	JSON.stringify(data, null, 2) +
	';\n';
if (process.argv.includes('--write')) writeFileSync(mobileFile(file), output);
assert.ok(
	read(file) === output,
	'Preview palettes changed. Run node mobile/scripts/check-design.mjs --write and review the diff.'
);
console.log(
	'Design passed for ' +
		themes.length +
		' themes, ' +
		native.length +
		' native palette file(s) and 3 brand assets.'
);
