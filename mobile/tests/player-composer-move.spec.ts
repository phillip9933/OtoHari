import { chooseOption } from './fixtures/inlineChoice';
import type { Section } from '../src/lib/boards/layout';
import { GRID_COLUMNS, GRID_ROWS, type GridRect } from '../src/lib/player/grid';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { expect, test, type Page } from '@playwright/test';

type Point = { x: number; y: number };
async function touchDrag(page: Page, from: Point, to: Point) {
	const cdp = await page.context().newCDPSession(page);
	try {
		const press = page.evaluate(
			() =>
				new Promise<number>((resolve) => {
					document.addEventListener('pointerdown', (event) => resolve(event.pointerId), {
						once: true,
						capture: true
					});
				})
		);
		await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [from] });
		const pointerId = await press;
		await page.waitForTimeout(450);
		// Android's long-click recognizer cancels the pointer stream while touch contact continues.
		expect(
			await page.evaluate(
				({ point, pointerId }) => {
					const target = document.elementFromPoint(point.x, point.y)!;
					const options = {
						pointerId,
						pointerType: 'touch',
						clientX: point.x,
						clientY: point.y,
						bubbles: true,
						cancelable: true
					};
					const suppressed = !target.dispatchEvent(new PointerEvent('contextmenu', options));
					target.dispatchEvent(new PointerEvent('pointercancel', options));
					target.dispatchEvent(new PointerEvent('lostpointercapture', options));
					return suppressed;
				},
				{ point: from, pointerId }
			)
		).toBe(true);
		for (let i = 1; i <= 6; i++)
			await cdp.send('Input.dispatchTouchEvent', {
				type: 'touchMove',
				touchPoints: [
					{ x: from.x + ((to.x - from.x) * i) / 6, y: from.y + ((to.y - from.y) * i) / 6 }
				]
			});
		await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
	} finally {
		await cdp.detach();
	}
}

async function startComposer(
	page: Page,
	seed: ([string, boolean] | Section)[],
	viewport = { width: 320, height: 700 }
) {
	const server = 'https://composer.example';
	const key = 'dn.mobile.layout.v1.' + JSON.stringify([server, 'listener', 'player']);
	await page.addInitScript(
		({ key, seed }) => {
			const rows = seed.map((item) =>
				Array.isArray(item) ? { id: item[0], sameRow: item[1], preview: true, title: '' } : item
			);
			localStorage.setItem(
				key,
				JSON.stringify(
					seed.every((item) => !Array.isArray(item)) ? { version: 3, sections: rows } : rows
				)
			);
		},
		{ key, seed }
	);
	await page.route(server + '/api/v3/**', async (route) => {
		const path = new URL(route.request().url()).pathname.slice('/api/v3'.length);
		const responses: Record<string, unknown> = {
			'/auth/providers': { local: true, oidc: false },
			'/auth/login': { token: 'fixture' },
			'/me': { id: 'listener', role: 'user', display_name: 'Listener' }
		};
		if (!Object.hasOwn(responses, path) && (await emptyBoardRead(route))) return;
		expect(Object.hasOwn(responses, path)).toBe(true);
		return route.fulfill({ json: responses[path] });
	});
	await page.setViewportSize(viewport);
	await page.goto('/');
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	await page.getByLabel('Server address').fill(server);
	await button('Continue').click();
	await page.getByLabel('Username', { exact: true }).fill('listener');
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await button('Sign in').click();
	await button('Settings').click();
	await button('Now Playing layout').click();
	await expect(page.locator('[data-player-grid]')).toBeVisible();
	await expect(button('Add item here')).toHaveCount(0);
	await expect(button('Add item')).toBeVisible();
	return { key, button };
}

function item(id: string, x: number, y: number, w: number, h: number): Section {
	return { id: 'player-' + id, title: '', preview: true, grid: { x, y, w, h } };
}
async function inspect(page: Page, name: string) {
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	await button('Select ' + name).click();
	await button('Edit item').click();
	return page.getByRole('dialog');
}
function tile(page: Page, id: string) {
	return page.locator('[data-player-grid] [data-section-id="player-' + id + '"]');
}
async function position(page: Page, id: string): Promise<GridRect> {
	const [canvas, rect] = await tile(page, id).evaluate(el => [
		el.closest('[data-player-grid]')!.getBoundingClientRect().toJSON(),
		el.getBoundingClientRect().toJSON()
	]);
	return {
		x: Math.round(((rect.x - canvas.x) * GRID_COLUMNS) / canvas.width),
		y: Math.round(((rect.y - canvas.y) * GRID_ROWS) / canvas.height),
		w: Math.round((rect.width * GRID_COLUMNS) / canvas.width),
		h: Math.round((rect.height * GRID_ROWS) / canvas.height)
	};
}

test('tapping tiles changes the selection and opens details only through Edit item', async ({
	page
}) => {
	const { button } = await startComposer(page, [
		item('title', 0, 0, 20, 7),
		item('artist', 0, 7, 20, 7)
	]);
	const title = button('Select Track title');
	const artist = button('Select Artist');
	const dialog = page.getByRole('dialog');
	await title.tap();
	await artist.tap();
	await expect(artist).toHaveAttribute('aria-pressed', 'true');
	await expect(title).toHaveAttribute('aria-pressed', 'false');
	await expect(dialog).toBeHidden();
	await artist.tap();
	await expect(dialog).toBeHidden();
	await expect(button('Undo layout edit')).toBeDisabled();
	await button('Edit item').tap();
	await expect(dialog.getByRole('heading', { name: 'Artist', exact: true })).toBeVisible();
	await button('Done').tap();
	await expect(artist).toHaveAttribute('aria-pressed', 'true');
});

test('a held touch moves a tile and undo and redo restore its snapped coordinates', async ({
	page
}) => {
	const { button, key } = await startComposer(page, [
		item('artist', 0, 3, 4, 3),
		item('title', 7, 0, 8, 2)
	]);
	const canvas = (await page.locator('[data-player-grid]').boundingBox())!;
	const r = (await tile(page, 'artist').boundingBox())!;
	const p = { x: r.x + 3, y: r.y + 3 };
	expect(
		await page.evaluate(
			({ x, y }) =>
				document
					.elementFromPoint(x, y)
					?.closest('[data-grid-handle]')
					?.getAttribute('data-grid-handle'),
			p
		)
	).not.toBe('resize');
	await touchDrag(page, p, {
		x: p.x + (5 * canvas.width) / GRID_COLUMNS,
		y: p.y + (2 * canvas.height) / GRID_ROWS
	});
	await expect.poll(() => position(page, 'artist')).toEqual({ x: 5, y: 5, w: 4, h: 3 });
	await button('Undo layout edit').click();
	expect(await position(page, 'artist')).toEqual({ x: 0, y: 3, w: 4, h: 3 });
	await button('Redo layout edit').click();
	await button('Apply layout').click();
	const saved: Section[] = await page.evaluate(
		(k) => JSON.parse(localStorage.getItem(k)!).sections,
		key
	);
	expect(saved.find((s) => s.id === 'player-artist')?.grid).toEqual({ x: 5, y: 5, w: 4, h: 3 });
});

test('a quick touch can scroll before the hold threshold without moving a field', async ({
	page
}) => {
	await startComposer(page, [item('artwork', 0, 0, 15, 10), item('title', 0, 10, 15, 2)]);
	await page.setViewportSize({ width: 320, height: 430 });
	const rect = (await tile(page, 'artwork').boundingBox())!;
	const from = { x: rect.x + rect.width / 2, y: Math.min(310, rect.y + rect.height - 5) };
	const cdp = await page.context().newCDPSession(page);
	try {
		await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [from] });
		for (let i = 1; i <= 8; i++)
			await cdp.send('Input.dispatchTouchEvent', {
				type: 'touchMove',
				touchPoints: [{ x: from.x, y: from.y - i * 10 }]
			});
		await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
	} finally {
		await cdp.detach();
	}
	await expect(page.getByRole('button', { name: 'Undo layout edit' })).toBeDisabled();
	expect(await position(page, 'artwork')).toEqual({ x: 0, y: 0, w: 15, h: 10 });
});

test('resizing a tile leaves its neighbors in place and preview uses the same grid in landscape', async ({
	page
}) => {
	const { button } = await startComposer(page, [
		item('toggle', 0, 5, 3, 4),
		item('next', 10, 5, 3, 4)
	]);
	await button('Select Play or pause').click();
	const handle = tile(page, 'toggle').locator('[data-grid-handle=resize]');
	await handle.scrollIntoViewIfNeeded();
	const h = (await handle.boundingBox())!,
		canvas = (await page.locator('[data-player-grid]').boundingBox())!;
	const x = h.x + h.width / 2,
		y = h.y + h.height / 2;
	expect(
		await page.evaluate(
			({ x, y }) =>
				document.elementFromPoint(x, y)?.closest<HTMLElement>('[data-grid-handle]')?.dataset
					.gridHandle,
			{ x, y }
		)
	).toBe('resize');
	await page.mouse.move(x, y);
	await page.mouse.down();
	await page.mouse.move(
		x + (3 * canvas.width) / GRID_COLUMNS,
		y + (2 * canvas.height) / GRID_ROWS,
		{ steps: 5 }
	);
	await page.mouse.up();
	await expect.poll(() => position(page, 'toggle')).toEqual({ x: 0, y: 5, w: 6, h: 6 });
	expect(await position(page, 'next')).toEqual({ x: 10, y: 5, w: 3, h: 4 });
	await button('Preview current draft').click();
	await page.setViewportSize({ width: 740, height: 360 });
	const preview = page.locator('[data-part=layout-preview]');
	await expect(preview).toBeVisible();
	const geometry = await preview.evaluate((dialog) => {
		const play = dialog.querySelector('[data-section-id=player-toggle]')!.getBoundingClientRect();
		const next = dialog.querySelector('[data-section-id=player-next]')!.getBoundingClientRect();
		return { widthRatio: play.width / next.width, rowOffset: Math.abs(play.y - next.y) };
	});
	expect(geometry.widthRatio).toBeCloseTo(2, 1);
	expect(geometry.rowOffset).toBeLessThan(2);
	await button('Back to editing').click();
	await expect.poll(() => position(page, 'toggle')).toEqual({ x: 0, y: 5, w: 6, h: 6 });
});

for (const [device, viewport] of [
	['Pixel 6', { width: 412, height: 915 }],
	['iPhone', { width: 390, height: 844 }]
] as const) {
	test('opening the portrait editor fits the ' + device + ' viewport', async ({ page }) => {
		const { button } = await startComposer(page, [item('artwork', 0, 0, 24, 20)], viewport);
		await expect(button('Apply layout')).toBeInViewport();
		await expect(button('Add item')).toBeInViewport();
		const main = page.locator('main');
		await expect
			.poll(() => main.evaluate((el) => el.scrollHeight - el.clientHeight))
			.toBeLessThanOrEqual(1);
		expect(await main.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1);
	});
}

test('the quick sheets add individual playback controls and save their styling', async ({
	page
}) => {
	const { button, key } = await startComposer(page, [
		item('toggle', 0, 3, 6, 8),
		item('next', 6, 3, 6, 8)
	]);
	const d = await inspect(page, 'Play or pause');
	await expect(d.getByRole('button', { name: 'Remove item' })).toBeInViewport();
	const removeBounds = (await d.getByRole('button', { name: 'Remove item' }).boundingBox())!;
	const doneBounds = (await d.getByRole('button', { name: 'Done', exact: true }).boundingBox())!;
	expect(doneBounds.x - removeBounds.x - removeBounds.width).toBeGreaterThanOrEqual(24);
	await expect(d.getByLabel('Section title')).toHaveCount(0);
	await d.locator('summary').filter({ hasText: /^Style/ }).click();
	const feedback = d.getByRole('combobox', { name: 'Haptic feedback' });
	await expect(feedback).toHaveAttribute('data-value', 'off');
	await chooseOption(feedback, 'firm');
	await expect(d.getByRole('button', { name: 'Place another item underneath' })).toHaveCount(0);
	await expect(d.getByLabel('Padding', { exact: true })).toBeHidden();
	await d.locator('summary').filter({ hasText: 'Spacing and alignment' }).click();
	await expect(d.getByLabel('Padding', { exact: true })).toHaveValue('0');
	await d.getByLabel('Padding', { exact: true }).fill('3');
	await d.locator('summary').filter({ hasText: 'Label' }).click();
	await d.getByRole('switch', { name: 'Show label' }).check();
	await d.getByLabel('Label name', { exact: true }).fill('Listen');
	await chooseOption(d.getByLabel('Label position', { exact: true }), 'above');
	await d.locator('summary').filter({ hasText: 'Icon size' }).click();
	await chooseOption(d.getByLabel('Icon sizing', { exact: true }), 'fill');
	await button('Done').click();
	for (const name of ['Play', 'Pause']) {
		await button('Add item').click();
		await d.getByRole('button', { name, exact: true }).click();
		await expect(button('Select ' + name)).toHaveAttribute('aria-pressed', 'true');
	}
	await button('Add item').click();
	await d.getByRole('button', { name: /^Play(?: On grid)?$/ }).click();
	await expect(button('Select Play')).toHaveCount(1);
	expect(await position(page, 'next')).toEqual({ x: 6, y: 3, w: 6, h: 8 });
	await button('Apply layout').click();
	const saved: Section[] = await page.evaluate(
		(k) => JSON.parse(localStorage.getItem(k)!).sections,
		key
	);
	expect(saved.find((s) => s.id === 'player-toggle')).toMatchObject({
		padding: 3,
		buttonHaptics: 'firm',
		showLabel: true,
		labelName: 'Listen',
		labelPosition: 'above',
		iconMode: 'fill'
	});
	for (const id of ['player-play', 'player-pause'])
		expect(saved.filter((s) => s.id === id)).toHaveLength(1);
});

test('seek times and lyrics settings round trip through save and custom text survives cancel', async ({
	page
}) => {
	const { button, key } = await startComposer(page, [
		item('timeline', 0, 3, 15, 3),
		item('lyrics', 0, 6, 3, 3),
		{ ...item('text', 0, 0, 15, 3), template: '{artist} · {album}' }
	]);
	let d = await inspect(page, 'Playback position');
	await d.locator('summary').filter({ hasText: /^Style$/ }).click();
	await chooseOption(d.getByLabel('Seek bar style'), 'waveform');
	await d.getByRole('checkbox', { name: 'Elapsed time', exact: true }).uncheck();
	await d.getByRole('checkbox', { name: 'Remaining time', exact: true }).check();
	await button('Done').click();
	d = await inspect(page, 'Lyrics');
	await d.locator('summary').filter({ hasText: 'Lyrics behavior' }).click();
	await chooseOption(d.getByLabel('Lyrics display'), 'sheet');
	await button('Done').click();
	await button('Apply layout').click();
	const saved: Section[] = await page.evaluate(
		(k) => JSON.parse(localStorage.getItem(k)!).sections,
		key
	);
	expect(saved.find((s) => s.id === 'player-lyrics')?.lyricsMode).toBe('sheet');
	expect(saved.find((s) => s.id === 'player-timeline')).toMatchObject({
		seekStyle: 'waveform',
		showRemaining: true,
		showElapsed: false
	});
	expect(saved.find((s) => s.id === 'player-text')?.template).toBe('{artist} · {album}');
	await button('Now Playing layout').click();
	d = await inspect(page, 'Custom text');
	await d.getByText('Item options', { exact: true }).click();
	await d.getByLabel('Text template').fill('Edited {title}');
	await button('Done').click();
	await button('Undo layout edit').click();
	d = await inspect(page, 'Custom text');
	await d.getByText('Item options', { exact: true }).click();
	await expect(d.getByLabel('Text template')).toHaveValue('{artist} · {album}');
	await button('Done').click();
	await button('Redo layout edit').click();
	await button('Cancel').click();
	const retained = await page.evaluate((k) => JSON.parse(localStorage.getItem(k)!).sections, key);
	expect(retained).toEqual(saved);
});

test('named player presets keep independent drafts and survive an orientation switch', async ({ page }) => {
	const { button } = await startComposer(page, [item('volume', 0, 35, 8, 5)]);
	const presets = page.getByRole('dialog');
	await button('Layout library').click();
	await presets.getByLabel('New preset name').fill('Bedside');
	await button('Save a copy').click();
	const choice = presets.getByRole('combobox', { name: 'Preset', exact: true });
	await chooseOption(choice, 'turntable');
	await button('Load into editor').click();
	await expect(tile(page, 'artwork').locator('[data-mechanism=turntable]')).toBeAttached();
	await button('Layout library').click();
	await button('Export').click();
	await chooseOption(presets.getByRole('combobox', {name:'Layout to export'}), 'Bedside');
	const exported = JSON.parse(await presets.getByLabel('Layout JSON', {exact:true}).inputValue());
	expect(exported.sections.map((field: Section) => field.id)).toEqual(['player-volume']);
	await button('Presets').click();
	await chooseOption(choice, 'saved:Bedside');
	await button('Share with QR code').click();
	await expect(presets.getByRole('combobox', {name: 'Layout to share'})).toContainText('Bedside');
	await expect(presets.getByRole('img', {name: 'OtoHari layout QR code'})).toBeVisible();
	await button('Presets').click();
	await button('Load into editor').click();
	await expect(tile(page, 'artwork')).toHaveCount(0);
	await expect(tile(page, 'volume')).toBeAttached();
	await button('Wide').click();
	await button('Layout library').click();
	await choice.click();
	await expect(page.getByRole('option', {name: 'Bedside'})).toHaveCount(0);
});

test('editing a bottom knob brings it above the sheet and toggling its label keeps the switch in place', async ({ page }) => {
	await page.emulateMedia({ reducedMotion: 'reduce' });
	const { button } = await startComposer(page, [{ ...item('seek', 12, 35, 8, 5), rotary: true }]);
	const dialog = await inspect(page, 'Seek bar');
	const knob = tile(page, 'seek');
	expect((await knob.boundingBox())!.y).toBeGreaterThanOrEqual(0);
	expect((await knob.boundingBox())!.y + (await knob.boundingBox())!.height).toBeLessThan((await dialog.boundingBox())!.y);
	await dialog.locator('summary', {hasText: 'Label'}).click();
	const toggle = dialog.getByRole('switch', {name: 'Show label'});
	await toggle.scrollIntoViewIfNeeded();
	const before = (await toggle.boundingBox())!.y;
	await toggle.check();
	expect((await toggle.boundingBox())!.y).toBeCloseTo(before, 0);
	await expect(dialog.getByLabel('Label name')).toBeVisible();
	await toggle.uncheck();
	await expect(dialog.getByLabel('Label name')).toHaveCount(0);
	await dialog.locator('summary', {hasText: 'Knob size'}).click();
	await dialog.getByLabel('Diameter (px)').fill('24');
	await button('Done').click();
	await expect(knob.locator('input[type=range]')).toHaveCount(1);
	await expect(knob.locator('[data-part=rotary-control]')).toHaveCSS('width', '24px');
});

test('volume colors preview live on a dial and persist when switching to a slider', async ({ page }) => {
	const { button, key } = await startComposer(page, [{ ...item('volume', 0, 0, 25, 24), rotary: true }]);
	const volume = tile(page, 'volume').locator('[data-part=player-volume]');
	const dialog = await inspect(page, 'Volume');
	await dialog.locator('summary', { hasText: /^Style$/ }).click();
	const mode = dialog.getByRole('combobox', { name: 'Control colors' });
	await chooseOption(mode, 'theme');
	await volume.evaluate(el => {
		el.style.setProperty('--text', '#171a1b');
		el.style.setProperty('--bg', '#ddee22');
	});
	await expect(volume.locator('.needle')).toHaveCSS('background-color', 'rgb(221, 238, 34)');
	await chooseOption(mode, 'custom');
	await dialog.getByRole('textbox', { name: 'Knob face' }).fill('#242628');
	await dialog.getByRole('textbox', { name: 'Knob indicator' }).fill('#12ab34');
	await expect(volume.locator('.knob-face')).toHaveCSS('background-color', 'rgb(36, 38, 40)');
	await expect(volume.locator('.needle')).toHaveCSS('background-color', 'rgb(18, 171, 52)');
	await chooseOption(dialog.getByRole('combobox', { name: 'Volume control' }), 'slider');
	await expect(dialog.getByRole('textbox', { name: 'Slider rail' })).toHaveValue('#242628');
	await expect(volume.locator('input[type=range]')).toHaveCSS('appearance', 'none');
	await button('Done').click();
	await button('Apply layout').click();
	expect(await page.evaluate(k => JSON.parse(localStorage.getItem(k)!).sections[0], key))
		.toMatchObject({ rotary: false, controlColorMode: 'custom', controlFaceColor: '#242628', controlIndicatorColor: '#12ab34' });
});

test('volume knobs switch between a fixed diameter above 64px and filling the tile', async ({ page }) => {
	const { button, key } = await startComposer(page, [{ ...item('volume', 0, 0, 25, 24), rotary: true }]);
	const dial = tile(page, 'volume').locator('[data-part=rotary-control]');
	const dialog = await inspect(page, 'Volume');
	await dialog.locator('summary', { hasText: /^Style$/ }).click();
	await chooseOption(dialog.getByRole('combobox', { name: 'Knob click feedback' }), 'firm');
	await dialog.locator('summary', { hasText: 'Knob size' }).click();
	await dialog.getByLabel('Diameter (px)').fill('96');
	await dialog.getByLabel('Diameter (px)').press('Tab');
	await expect(dial).toHaveCSS('width', '96px');
	await chooseOption(dialog.getByRole('combobox', {name: 'Knob sizing'}), 'fill');
	await expect(dialog.getByLabel('Diameter (px)')).toHaveCount(0);
	expect(await dial.evaluate(el => parseFloat(getComputedStyle(el).width))).toBeGreaterThan(96);
	await button('Done').click();
	await button('Apply layout').click();
	expect(await page.evaluate(k => JSON.parse(localStorage.getItem(k)!).sections[0], key))
		.toMatchObject({iconMode: 'fill', knobSize: 96, buttonHaptics: 'firm'});
});
