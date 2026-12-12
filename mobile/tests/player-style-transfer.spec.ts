import { chooseOption } from './fixtures/inlineChoice';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { readFile, writeFile } from 'node:fs/promises';
import { expect, test, type Page } from '@playwright/test';
import { playerCanvas, packPlayerCanvas, playerColumns } from '../src/lib/player/composition';

import { isPlayerGrid, toPlayerGrid } from '../src/lib/player/grid';
import { builtInPlayerPresets, playerPreset } from '../src/lib/player/mediaPresets';
import type { Section } from '../src/lib/boards/layout';
import { exportPlayerStyle, importPlayerStyle } from '../src/lib/player/playerStyle';

test('shared turntable layouts preserve custom RPM and read older record speeds', () => {
	const art: Section = { id: 'player-artwork', title: '', preview: true, artworkStyle: 'turntable' };
	const glass = { ...art, playerFinish: 'frosted' } as const;
	expect(importPlayerStyle(exportPlayerStyle([glass]))[0].playerFinish).toBe('frosted');
	const file = JSON.parse(exportPlayerStyle([art]));
	function readSpeed(recordSpeed: unknown) {
		return importPlayerStyle(JSON.stringify({ ...file, sections: [{ ...art, recordSpeed }] }))[0].recordSpeed;
	}
	expect(readSpeed('lp')).toBe(100 / 3);
	expect(readSpeed('single')).toBe(45);
	for (const recordSpeed of [5, 7.5, 45, 'ludicrous'] as const) {
		expect(importPlayerStyle(exportPlayerStyle([{ ...art, recordSpeed }]))[0].recordSpeed).toBe(recordSpeed);
	}
	for (const invalid of [0, 4.9, 46, '7.5']) expect(() => readSpeed(invalid)).toThrow();
});

test('media choices share in player layouts and preserve the retired jog wheel tile', () => {
	const art: Section = { id: 'player-artwork', title: '', preview: true };
	for (const options of [
		{ artworkStyle: 'cassette', artworkFinish: 'berry', mediaLabel: 'track', mediaOrientation: 'vertical', cassetteDesign: 'portable' },
		{ artworkStyle: 'cd', artworkFinish: 'ivory', mediaLabel: 'artwork', cdDesign: 'portable', seekStyle: 'lcd', buttonStyle: 'recessed' },
		{ artworkStyle: 'turntable', deckDesign: 'halo', armDesign: 'listening-room', artworkFinish: 'cobalt' }
	] as const) {
		const section = { ...art, ...options };
		expect(importPlayerStyle(exportPlayerStyle([section]))[0]).toEqual(section);
	}
	const section = { ...art, artworkStyle: 'turntable', grid: { x: 2, y: 3, w: 12, h: 14 } } as const;
	const file = JSON.parse(exportPlayerStyle([section]));
	file.sections[0].artworkStyle = 'record';
	expect(importPlayerStyle(JSON.stringify(file))[0]).toEqual(section);
});

test('record controls and text styles survive a layout share', () => {
	const sections: Section[] = [
		{ id: 'player-toggle', title: '', preview: true, buttonStyle: 'glass-round' },
		{ id: 'player-favorite', title: '', preview: true, buttonStyle: 'push' },
		{ id: 'player-timeline', title: '', preview: true, seekStyle: 'glow' },
		{ id: 'player-title', title: '', preview: true, infoStyle: 'sleeve' }
	];
	expect(importPlayerStyle(exportPlayerStyle(sections))).toEqual(sections);
});

test('each built-in media preset fits and shares in portrait and landscape', () => {
	for (const [preset] of builtInPlayerPresets) {
		for (const target of ['player', 'player-wide'] as const) {
			const sections = playerPreset(preset, target);
			expect(isPlayerGrid(sections), preset + '/' + target).toBe(true);
			expect(importPlayerStyle(exportPlayerStyle(sections))).toEqual(sections);
			if (preset === 'classic' || preset === 'turntable') continue;
			expect(sections.find((s) => s.id === 'player-artwork')).toMatchObject({
				artworkBehind: true, grid: { x: 0, y: 0, w: 30, h: 40 }
			});
		}
	}
});

const layout: Section[] = [
	{
		id: 'player-text-12',
		title: 'Side A',
		preview: false,
		align: 'end',
		width: 2,
		minHeight: 88,
		contentWidth: 75,
		textSize: 'large',
		template: '{artist} — {title}'
	},
	{ id: 'player-toggle', title: 'Play', preview: true, sameRow: true, width: 1 }
];
test('versioned player layout JSON round trips supported options and rejects malformed input', () => {
	const encoded = exportPlayerStyle(layout),
		base = JSON.parse(encoded),
		[first] = layout;
	expect(importPlayerStyle(encoded)).toEqual(layout);
	expect(importPlayerStyle(exportPlayerStyle([]))).toEqual([]);
	const long = Array.from({ length: 225 }, (_, index) => ({
		...first,
		id: 'player-text-' + (index + 2),
		template: 'x'.repeat(104)
	}));
	expect(importPlayerStyle(exportPlayerStyle(long))).toEqual(long);
	expect(exportPlayerStyle([{ ...first, extra: 'private' } as Section])).not.toContain('private');
	for (const sections of [
		[null],
		[{ ...first, id: 'library-albums' }],
		[{ ...first, id: 'player-text-01' }],
		[first, first],
		[{ ...first, bad: true }],
		[{ ...first, template: 12 }],
		[{ ...first, template: 'x'.repeat(513) }],
		[{ ...first, id: 'player-toggle' }],
		[{ ...first, title: 't'.repeat(65) }],
		[{ ...first, preview: 0 }],
		[{ ...first, sameRow: 'true' }],
		[{ ...first, width: 0 }],
		[{ ...first, minHeight: 641 }],
		[{ ...first, contentWidth: 19 }],
		[{ ...first, placement: 'hidden' }],
		[{ ...first, align: 'middle' }],
		[{ ...first, textSize: 'giant' }]
	])
		expect(() => importPlayerStyle(JSON.stringify({ ...base, sections }))).toThrow();
	for (const value of [
		{ ...base, version: 2 },
		{ ...base, format: 'different' },
		null,
		layout,
		{ ...base, extra: true },
		{ ...base, sections: {} }
	])
		expect(() => importPlayerStyle(JSON.stringify(value))).toThrow();
	expect(() => importPlayerStyle('x'.repeat(65537))).toThrow(/64 KiB/);
	expect(() => importPlayerStyle('界'.repeat(25000))).toThrow(/64 KiB/);
});

test('artwork treatments and individual playback keys survive a portable layout round trip', () => {
	const fields: Section[] = [
		{ id: 'player-artwork', artworkStyle: 'turntable', deckDesign: 'classic', armDesign: 'listening-room', artworkFinish: 'silver', recordCoverage: 'full', spinArtwork: false,
			playerFinish: 'walnut', artworkBehind: true },
		{ id: 'player-play', buttonStyle: 'rocker', buttonFinish: 'gold', buttonHaptics: 'off',
			buttonColor: '#c4cdd1', buttonIconColor: '#202a30' },
		{ id: 'player-pause', buttonStyle: 'round', buttonHaptics: 'firm' },
		{ id: 'player-seek', seekStyle: 'fader', faderOpacity: 0, controlColorMode: 'theme' },
		{ id: 'player-volume', rotary: true, knobStyle: 'listening-room', knobSize: 140, iconMode: 'fill',
			controlColorMode: 'custom', controlFaceColor: '#171a1b', controlIndicatorColor: '#dddd22' }
	].map(
		(item, y) => ({ ...item, title: '', preview: true, grid: { x: 0, y, w: 5, h: 1 } }) as Section
	);
	fields[0] = { ...fields[0], grid: { x: 0, y: 0, w: 5, h: 2 } };
	const file = JSON.parse(exportPlayerStyle(fields));
	expect(importPlayerStyle(JSON.stringify(file))).toEqual(fields);
	for (const option of [
		'artworkStyle',
		'deckDesign',
		'armDesign',
		'artworkFinish',
		'playerFinish',
		'artworkBehind',
		'recordCoverage',
		'spinArtwork',
		'buttonColor',
		'buttonIconColor',
		'buttonStyle',
		'buttonFinish',
		'faderOpacity',
		'controlColorMode',
		'controlFaceColor',
		'controlIndicatorColor',
		'buttonHaptics',
		'knobStyle',
		'rotary'
	]) {
		const sections = [{ ...fields[0], [option]: 'unknown' }];
		expect(() => importPlayerStyle(JSON.stringify({ ...file, sections }))).toThrow(option);
	}
});

test('fixed grid JSON keeps positions and icon sizing and rejects overlaps or invalid coordinates', () => {
	const tiles: Section[] = [
		{ ...layout[0], grid: { x: 0, y: 2, w: 6, h: 3 } },
		{ ...layout[1], grid: { x: 6, y: 2, w: 3, h: 3 }, iconMode: 'fill' }
	];
	const exported = exportPlayerStyle(tiles);
	expect(JSON.parse(exported).version).toBe(3);
	expect(importPlayerStyle(exported)).toEqual(tiles);
	for (const grid of [
		{ x: 5, y: 2, w: 3, h: 3 },
		{ x: 29, y: 0, w: 2, h: 1 },
		{ x: 0, y: 19.5, w: 1, h: 1 },
		{ x: 0, y: 0, w: 1, h: 1, unexpected: 'x' },
		undefined
	]) {
		const sections = [tiles[0], { ...tiles[1], grid }];
		expect(() =>
			importPlayerStyle(JSON.stringify({ ...JSON.parse(exported), sections }))
		).toThrow();
	}
});

test('version 2 layouts keep their proportions and finer edits round trip at the new precision', () => {
	const encode = (version: number, grid: unknown) =>
		JSON.stringify({
			format: 'droppedneedle-player-layout',
			version,
			sections: [{ ...layout[1], grid }]
		});
	const upgraded = importPlayerStyle(encode(2, { x: 2, y: 17, w: 13, h: 3 }));
	expect(upgraded[0].grid).toEqual({ x: 4, y: 34, w: 26, h: 6 });
	expect(() => importPlayerStyle(encode(2, { x: 2, y: 18, w: 13, h: 3 }))).toThrow();
	expect(() => importPlayerStyle(encode(2, { x: 2, y: 17, w: 14, h: 3 }))).toThrow();
	const fine = [{ ...upgraded[0], grid: { x: 5, y: 35, w: 25, h: 5 } }];
	expect(importPlayerStyle(exportPlayerStyle(fine))).toEqual(fine);
});

test('version 1 layouts migrate removed controls and preserve nested header and body fields', () => {
	const original: Section[] = [
		{ id: 'player-menu', title: 'Menu', preview: true, placement: 'header' },
		{ id: 'player-close', title: '', preview: true, placement: 'header' },
		{ id: 'player-title', title: '', preview: true, placement: 'header', stack: true },
		{ id: 'player-tools', title: 'Song', preview: true },
		{
			id: 'player-text',
			title: '',
			preview: true,
			sameRow: true,
			stack: true,
			template: '{album}',
			labelName: 'Album',
			labelPosition: 'above',
			showLabel: true
		},
		{
			id: 'player-seek',
			title: '',
			preview: true,
			seekStyle: 'waveform',
			showRemaining: true,
			showElapsed: false
		},
		{ id: 'player-lyrics', title: '', preview: true, lyricsMode: 'sheet' }
	];
	const migrated = importPlayerStyle(exportPlayerStyle(original));
	expect(migrated.map((s) => s.id)).toEqual([
		'player-close',
		'player-title',
		'player-more',
		'player-text',
		'player-seek',
		'player-lyrics'
	]);
	const canvas = playerCanvas(migrated);
	expect(playerColumns(canvas[0])[0].map((s) => s.id)).toEqual(['player-close', 'player-title']);
	expect(playerColumns(canvas[1])[0].map((s) => s.id)).toEqual(['player-more', 'player-text']);
	expect(
		packPlayerCanvas(
			playerCanvas(importPlayerStyle(exportPlayerStyle(packPlayerCanvas(canvas, [])))),
			[]
		)
	).toEqual(packPlayerCanvas(canvas, []));
});
const server = 'https://layout.example/music',
	key = 'dn.mobile.layout.v1.' + JSON.stringify([server, 'listener', 'player']);
async function openEditor(page: Page) {
	await page.route(server + '/api/v3/**', async (route) => {
		const req = route.request(),
			p = new URL(req.url()).pathname.slice('/music/api/v3'.length),
			json = (data: unknown) => route.fulfill({ json: data });
		if (p === '/auth/providers') return json({ local: true, oidc: false });
		if (p === '/auth/login') return json({ token: 'fixture' });
		expect(req.headers().authorization).toBe('Bearer fixture');
		if (p === '/me') return json({ id: 'listener', role: 'user', display_name: 'Listener' });
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected fixture request ' + p);
	});
	await page.goto('/');
	await page.getByLabel('Server address').fill(server);
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByLabel('Username', { exact: true }).fill('listener');
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Home', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	const edit = page.getByRole('button', { name: 'Now Playing layout' }),
		share = async () => {
			await page.getByRole('button', {name: 'Layout library'}).click();
			await page.getByRole('button', {name: 'Export', exact: true}).click();
		},
		input = page.getByLabel('Shared layout JSON'),
		output = page.getByLabel('Layout JSON', { exact: true }),
		preview = page.getByRole('button', { name: 'Review imported layout', exact: true }),
		load = page.getByRole('button', { name: 'Load into editor', exact: true });
	await edit.click();
	await expect(page.getByRole('button', { name: 'Save layout file' })).toHaveCount(0);
	await share();
	return { share, input, output, preview, load };
}

test('a shared player layout previews first, preserves invalid drafts and saves only through the composer', async ({
	page
}) => {
	await page.addInitScript(() => {
		Object.defineProperty(navigator, 'clipboard', {
			configurable: true,
			value: { writeText: () => Promise.reject(new Error('Clipboard unavailable')) }
		});
	});
	const { share, input, output, preview, load } = await openEditor(page);
	const original = await output.inputValue();
	await page.getByRole('button', { name: 'Copy layout', exact: true }).click();
	await expect(
		page.getByText('Layout text selected. Use your device’s Copy command.')
	).toBeVisible();
	expect(
		await output.evaluate((el) => {
			const input = el as HTMLTextAreaElement;
			return input.selectionEnd - input.selectionStart;
		})
	).toBe(original.length);
	await page.evaluate(() =>
		Object.defineProperty(navigator, 'clipboard', {
			configurable: true,
			value: {
				writeText: async (text: string) => {
					sessionStorage.setItem('copy-fixture', text);
				}
			}
		})
	);
	await page.getByRole('button', { name: 'Copy layout', exact: true }).click();
	await expect(page.getByText('Layout copied.', { exact: true })).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('copy-fixture'))).toBe(original);
	await page.getByRole('button', { name: 'Import', exact: true }).click();
	await input.fill(exportPlayerStyle(layout));
	await preview.click();
	await expect(page.getByText('1 row · 2 elements')).toBeVisible();
	await input.fill('{');
	await expect(load).toHaveCount(0);
	await preview.click();
	await expect(page.getByText('Enter valid layout JSON.')).toBeVisible();
	await page.getByRole('button', { name: 'Export', exact: true }).click();
	expect(await output.inputValue()).toBe(original);
	async function importDraft() {
		await page.getByRole('button', { name: 'Import', exact: true }).click();
		await input.fill(exportPlayerStyle(layout));
		await preview.click();
		await load.click();
		await share();
		const draft = importPlayerStyle(await output.inputValue());
		expect(draft).toEqual(toPlayerGrid(layout));
	}
	await importDraft();
	expect(await page.evaluate((k) => localStorage.getItem(k), key)).toBeNull();
	await page.getByRole('button', {name:'Done', exact:true}).click();
	await page.getByRole('button', { name: 'Cancel', exact: true }).click();
	await page.getByRole('button', { name: 'Now Playing layout', exact: true }).click();
	await share();
	expect(await output.inputValue()).toBe(original);
	await importDraft();
	await page.getByRole('button', {name:'Done', exact:true}).click();
	await page.getByRole('button', { name: 'Apply layout', exact: true }).click();
	const saved = await page.evaluate((k) => localStorage.getItem(k), key);
	expect(JSON.parse(saved!)).toEqual({
		version: 3,
		itemStyles: true,
		sections: toPlayerGrid(layout)
	});
});

test('layout files round trip offline through review, cancellation and an explicit save', async ({
	page
}) => {
	const { share, input, output, load } = await openEditor(page);
	const original = await output.inputValue();
	const draft = exportPlayerStyle(layout);
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	async function choose(data: Buffer | null) {
		const chooser = page.waitForEvent('filechooser');
		await button('Choose layout file').click();
		await (
			await chooser
		).setFiles(data ? { name: 'layout.json', mimeType: 'application/json', buffer: data } : []);
	}

	await page.context().setOffline(true);
	await button('Import').click();
	await choose(Buffer.from(draft));
	await expect(page.getByText('1 row · 2 elements')).toBeVisible();
	await choose(null);
	await expect(input).toHaveValue(draft);
	await expect(load).toBeVisible();
	await choose(Buffer.from('{'));
	await expect(page.getByRole('alert')).toHaveText('Enter valid layout JSON.');
	await expect(load).toHaveCount(0);
	await choose(Buffer.from([0xc3, 0x28]));
	await expect(page.getByRole('alert')).toHaveText('Could not read this layout as UTF-8 text.');
	await choose(Buffer.alloc(65537, ' '));
	await expect(page.getByRole('alert')).toHaveText('Use a layout no larger than 64 KiB.');
	await button('Export').click();
	await expect(output).toHaveValue(original);
	await button('Import').click();
	await choose(Buffer.from(draft));
	await load.click();
	await share();
	const exported = await output.inputValue();
	const downloading = page.waitForEvent('download');
	await button('Save layout file').click();
	const download = await downloading;
	expect(download.suggestedFilename()).toBe('otohari-player-layout.json');
	const bytes = await readFile((await download.path())!);
	expect(bytes.toString('utf8')).toEqual(exported);
	expect(importPlayerStyle(exported)).toEqual(toPlayerGrid(layout));
	await button('Done').click();
	await button('Cancel').click();
	expect(await page.evaluate((k) => localStorage.getItem(k), key)).toBeNull();

	await button('Now Playing layout').click();
	await share();
	await expect(output).toHaveValue(original);
	await button('Import').click();
	await choose(bytes);
	await expect(input).toHaveValue(exported);
	await expect(
		page.getByText('30 × 40 · ' + toPlayerGrid(layout).length + ' elements')
	).toBeVisible();
	await load.click();
	expect(await page.evaluate((k) => localStorage.getItem(k), key)).toBeNull();
	await button('Apply layout').click();
	const saved = await page.evaluate((k) => localStorage.getItem(k), key);
	expect(JSON.parse(saved!)).toEqual({
		version: 3,
		itemStyles: true,
		sections: toPlayerGrid(layout)
	});
});

test('a branded record player QR image reopens the same layout for review', async ({page}, testInfo) => {
	const {share, output, input, load} = await openEditor(page);
	const button = (name: string) => page.getByRole('button', {name, exact:true});
	await button('Presets').click();
	await chooseOption(page.getByLabel('Preset', {exact:true}), 'turntable');
	await button('Load into editor').click();
	await button('Select Artwork').click();
	await button('Edit item').click();
	await page.getByRole('dialog').locator('summary').filter({hasText: 'Style'}).click();
	const speed = page.getByRole('listbox', {name: 'Record speed (RPM)'});
	await speed.press('Home');
	await expect(speed.getByRole('option', {selected: true})).toHaveText('5 RPM');
	await speed.press('End');
	await expect(speed.getByRole('option', {selected: true})).toHaveText('Ludicrous');
	await button('Done').click();
	await share();
	const layout = JSON.parse(await output.inputValue());
	expect(layout.sections.some((s: Section) => s.artworkStyle === 'turntable' && s.recordSpeed === 'ludicrous')).toBe(true);
	await button('Presets').click();
	await button('Share with QR code').click();
	await expect(page.getByRole('combobox', {name:'Layout to share', exact:true})).toContainText('Current edits');
	const image = page.getByRole('img', { name:'OtoHari layout QR code' });
	await expect(image).toBeVisible();
	const png = Buffer.from((await image.getAttribute('src'))!.split(',')[1], 'base64');
	const artifact = testInfo.outputPath('OtoHari-record-player.png');
	await writeFile(artifact, png);
	await testInfo.attach('OtoHari-record-player.png', {path: artifact, contentType:'image/png'});
	const displayed = await image.screenshot();
	await button('Import').click();
	await page.getByLabel('Layout QR image', {exact:true}).setInputFiles({name:'screenshot.png', mimeType:'image/png', buffer:displayed});
	await expect(load).toBeVisible();
	expect(JSON.parse(await input.inputValue())).toEqual(layout);
	expect(await page.evaluate(key => localStorage.getItem(key),key)).toBeNull();
});
