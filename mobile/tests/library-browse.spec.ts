import { fileURLToPath } from 'node:url';
import { localSignIn } from './fixtures/localSignIn';
import { chooseOption } from './fixtures/inlineChoice';
import { touchRange } from './fixtures/touchRange';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { expect, test } from '@playwright/test';

test('browse a library artist, open their album and keep a favorite across views', async ({
	page
}) => {
	const server = 'https://music.example/dn';
	let favorite = false;
	await page.route(server + '/api/v3/**', async (route) => {
		const request = route.request(),
			url = new URL(request.url()),
			path = url.pathname.replace('/dn/api/v3', '');
		const json = (data: unknown) => route.fulfill({ json: data });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'synthetic' });
		expect(request.headers().authorization).toBe('Bearer synthetic');
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener', role: 'user' });
		const album = {
			id: 'album-one',
			title: 'Return Trip',
			artist_name: 'Night Train',
			favorite,
			art_missing: true
		};
		if (path === '/me/section-prefs') return json({ pages: { home: [] } });
		if (path === '/home') return json({ sections: [], refreshing: false });
		if (path === '/library/albums')
			return json({
				items: url.searchParams.get('favorites') === 'true' && !favorite ? [] : [album],
				next: null
			});
		if (path === '/library/artists')
			return json({
				items: [
					{ id: 'artist-one', name: 'Night Train', album_count: 1, track_count: 1, favorite: false }
				],
				next: null
			});
		if (path === '/library/artists/artist-one/albums')
			return json({
				items: [album, { ...album, id: 'album-two', title: 'Last train' }],
				next: null
			});
		if (path === '/library/albums/match/album-one')
			return json({
				items: [
					{
						id: 'song',
						title: 'Overnight',
						album_title: album.title,
						artist_name: 'Night Train',
						disc_number: 1,
						track_number: 1,
						art_missing: true
					}
				],
				total: 1
			});
		if (path === '/favorites/album/album-one' && request.method() === 'PUT') {
			favorite = request.postDataJSON().favorited;
			return json({ kind: 'album', item_id: 'album-one', favorited: favorite });
		}
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected fixture request ' + path);
	});
	await page.goto('/');
	await page.getByLabel('Server address').fill(server);
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByLabel('Username').fill('listener');
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Artists', exact: true }).click({ timeout: 2500 });
	await page.getByRole('button', { name: 'Night Train', exact: true }).click();
	const art = page.locator('[data-part=local-artist-detail] [data-part=album-card]');
	await expect(art).toHaveCount(2);
	const touch = await touchRange(page);
	await art.first().scrollIntoViewIfNeeded();
	await touch.hold(art.first());
	await expect(page.getByText('1 selected', { exact: true })).toBeVisible();
	await touch.move(art.last());
	await expect(page.getByText('2 selected', { exact: true })).toBeVisible();
	await touch.lift();
	await touch.close();
	await page.getByRole('button', { name: 'Cancel selection', exact: true }).click();
	await page.getByRole('button', { name: /Return Trip/ }).click();
	await page.getByRole('button', { name: 'Favorite album', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Remove album from favorites' })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(page.getByRole('heading', { name: 'Night Train', exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await page.getByRole('button', { name: 'Back to Library', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Albums', exact: true }).click();
	await page.getByRole('button', { name: 'Collection filters' }).click();
	await page.getByRole('switch', { name: 'Favorites only' }).check();
	await expect(page.getByRole('button', { name: /Return Trip/ })).toBeVisible();
	expect(favorite).toBe(true);
});

test('rating and format filters preserve the server cursor and stay off previews', async ({
	page
}) => {
	const server = 'https://music.example/dn',
		lookups: string[] = [];
	const album = (id: string, title: string) => ({
		id,
		title,
		artist_name: 'Jasper',
		art_missing: true
	});
	const song = (id: string, title: string) => ({ ...album(id, title), album_title: 'Sparks' });
	let formatReads = 0;
	await page.route(server + '/api/v3/**', async (route) => {
		const req = route.request(),
			url = new URL(req.url()),
			path = url.pathname.replace('/dn/api/v3', ''),
			p = url.searchParams;
		const json = (body: unknown) => route.fulfill({ json: body });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'fixture' });
		expect(req.method()).toBe('GET');
		expect(req.headers().authorization).toBe('Bearer fixture');
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener' });
		if (path === '/me/section-prefs') return json({ pages: { home: [] } });
		if (path === '/home') return json({ sections: [], refreshing: false });
		if (path === '/library/albums/formats') {
			formatReads++;
			if (formatReads === 1) return route.fulfill({ status: 503, json: {} });
			return json({
				items: [
					{ format: 'flac', album_count: 2 },
					{ format: 'mp3', album_count: 1 }
				]
			});
		}
		if (path === '/library/stats') return json({ format_breakdown: { alac: 20, wav: 2 } });
		if (path === '/library/albums') {
			lookups.push(path + '?' + p);
			if (
				p.get('rating') === '4' &&
				p.get('formats') === 'flac' &&
				p.get('format_mode') === 'with'
			) {
				expect(p.get('rating_mode')).toBe('at_least');
				return p.has('after')
					? json({ items: [album('second', 'Encore')], next: null })
					: json({ items: [album('first', 'Session')], next: 'continue-4-flac' });
			}
			return json({ items: [album('base', 'Overture')], next: null });
		}
		if (path === '/library/tracks') {
			lookups.push(path + '?' + p);
			const match =
				p.get('rating') === '2' &&
				p.get('rating_mode') === 'at_most' &&
				p.get('formats') === 'alac,wav' &&
				p.get('format_mode') === 'without';
			return json({
				items: [song(match ? 'other' : 'one', match ? 'Open air' : 'Silent lake')],
				next: null
			});
		}
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected fixture request ' + path);
	});
	await page.goto('/');
	await page.getByLabel('Server address').fill(server);
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByLabel('Username').fill('listener');
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await expect(page.getByText('Rating and format', { exact: true })).toHaveCount(0);
	await page.getByRole('button', { name: 'Browse Albums' }).click();
	await expect(page.getByRole('button', { name: /Overture/ })).toBeVisible();
	expect(formatReads).toBe(0);
	await page.getByRole('button', { name: 'Collection filters' }).click();
	await page.getByRole('button', { name: '4 stars', exact: true }).click();
	await page.getByRole('button', { name: 'Add rule', exact: true }).click();
	await chooseOption(page.getByLabel('Field', { exact: true }), 'format');
	await page.getByRole('button', { name: 'Retry formats' }).click();
	await chooseOption(page.getByLabel('Audio format', { exact: true }), 'flac');
	await page.getByRole('button', { name: 'Apply', exact: true }).click();
	await expect(page.getByRole('button', { name: /Session/ })).toBeVisible();
	await page.getByRole('button', { name: 'More albums' }).click();
	await expect(page.getByRole('button', { name: /Encore/ })).toBeVisible();
	expect(
		lookups.some(
			(u) =>
				u.includes('after=continue-4-flac') && u.includes('rating=4') && u.includes('formats=flac')
		)
	).toBe(true);
	await page.getByRole('button', { name: 'Clear filters' }).click();
	await expect(page.getByRole('button', { name: /Overture/ })).toBeVisible();
	await page.getByRole('button', { name: 'Back to Library' }).click();
	await page.getByRole('button', { name: 'Browse Tracks' }).click();
	await page.getByRole('button', { name: 'Collection filters' }).click();
	await page.getByRole('button', { name: 'Add rule', exact: true }).click();
	await chooseOption(page.getByLabel('Field', { exact: true }), 'format');
	await expect(page.getByRole('checkbox', { name: 'FLAC' })).toHaveCount(0);
	await chooseOption(page.getByLabel('Audio format', { exact: true }), 'alac');
	await chooseOption(page.getByLabel('Condition', { exact: true }), 'isNot');
	await page.getByRole('button', { name: 'Add rule', exact: true }).click();
	await chooseOption(page.getByLabel('Field', { exact: true }), 'format');
	await chooseOption(page.getByLabel('Audio format', { exact: true }), 'wav');
	await chooseOption(page.getByLabel('Condition', { exact: true }), 'isNot');
	await page.getByRole('button', { name: 'Apply', exact: true }).click();
	await page.getByRole('button', { name: '2 stars', exact: true }).click();
	await page.getByRole('button', { name: 'At most', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Play Open air', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Collection filters' }).click();
	const applied = page.getByRole('list', { name: 'Filters applied' });
	await expect(applied.getByText('At most 2 stars')).toBeVisible();
	await expect(applied.getByText('Without ALAC, WAV')).toBeVisible();
	await page.getByRole('button', { name: 'Clear filters' }).click();
	await expect(page.getByRole('button', { name: 'Play Silent lake', exact: true })).toBeVisible();
	expect(lookups.at(-1)).not.toMatch(/formats=|rating=|after=/);
});

test('quick filters and smart rules stay visible and match tracks beyond the first page', async ({
	page
}) => {
	const server = 'https://browse-rules.example';
	const song = (id: string, title: string, artist_name: string, year: number) => ({
		id,
		title,
		artist_name,
		format: id === '2' ? 'flac' : 'mp3',
		year,
		art_missing: true
	});
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const send = (json: unknown) => route.fulfill({ json });
		switch (url.pathname.slice(7)) {
			case '/auth/providers':
				return send({ local: true, oidc: false });
			case '/auth/login':
				return send({ token: 'fixture' });
			case '/me':
				return send({ id: 'member', display_name: 'Member', role: 'user' });
			case '/stream/local/3':
				return route.fulfill({
					path: fileURLToPath(
						new URL('../../server/tests/fixtures/library/management_full.wav', import.meta.url)
					),
					contentType: 'audio/wav'
				});
			case '/library/stats':
				return send({ format_breakdown: { flac: 3 } });
			case '/library/tracks':
				return send(
					url.searchParams.has('after')
						? { items: [song('3', 'Daybreak', 'Sól', 2004)], next: null }
						: {
								items: [
									song('1', 'Northern Sky', 'Solar', 1975),
									song('2', 'Homebound', 'Luna', 1980)
								],
								next: 'page2'
							}
				);
		}
		if (await emptyBoardRead(route)) return;
		throw Error(url.pathname);
	});
	await localSignIn(page, server);
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	await button('Library').click();
	await button('Browse Tracks').click();
	await button('Collection filters').click();
	const placeholder = page.getByText('No filters applied', { exact: true });
	const panel = page.getByRole('group', { name: 'Collection filters', exact: true });
	const panelTop = () =>
		panel.evaluate((el) => el.getBoundingClientRect().top + (el.closest('main')?.scrollTop ?? 0));
	await page.setViewportSize({ width: 320, height: 720 });
	await expect(placeholder).toBeVisible();
	await expect(button('Clear filters')).toBeDisabled();
	const initialTop = await panelTop();
	await page.screenshot({ path: test.info().outputPath('filter-options.png') });
	await page.getByRole('switch', { name: 'Favorites only' }).check();
	const summary = page.getByRole('list', { name: 'Filters applied' });
	await expect(summary.getByText('Favorites only')).toBeVisible();
	await expect(placeholder).toHaveCount(0);
	expect(await panelTop()).toBe(initialTop);
	await button('4 stars').click();
	await expect(summary.getByText('At least 4 stars')).toBeVisible();
	expect(await panelTop()).toBe(initialTop);
	await button('Clear filters').click();
	await expect(summary).toHaveCount(0);
	await expect(placeholder).toBeVisible();
	expect(await panelTop()).toBe(initialTop);
	await button('Collection filters').click();
	await expect(placeholder).toHaveCount(0);
	await button('Collection filters').click();
	const group = page.getByRole('group', { name: 'Smart filters' });
	const fields = group.getByRole('combobox', { name: 'Field', exact: true });
	const conditions = group.getByRole('combobox', {
		name: 'Condition',
		exact: true
	});
	await button('Add rule').click();
	await chooseOption(fields.nth(0), 'artist');
	await group.getByLabel('Value', { exact: true }).nth(0).fill('sol');
	await button('Add rule').click();
	await chooseOption(fields, 'year');
	await chooseOption(conditions, 'atLeast');
	await group.getByLabel('Value', { exact: true }).fill('2000');
	await group.getByRole('button', { name: 'Apply', exact: true }).click();
	await button('Collection filters').click();
	await expect(button('Play Daybreak')).toBeVisible();
	await expect(button('Play Northern Sky')).toHaveCount(0);
	await expect(button('Play Homebound')).toHaveCount(0);
	await expect(summary).toContainText('Artist contains “sol” AND Release year ≥ 2000');
	await page.screenshot({
		path: test.info().outputPath('active-smart-filters.png')
	});
	await button('Collection filters').click();
	await expect(button('Add group')).toHaveCount(0);
	await expect(button('More filters')).toHaveCount(0);
	await button('Add rule').click();
	await chooseOption(fields, 'format');
	await chooseOption(page.getByLabel('Audio format', { exact: true }), 'flac');
	await group.getByRole('button', { name: 'Match any of these' }).click();
	await group.scrollIntoViewIfNeeded();
	await group.screenshot({ path: test.info().outputPath('rule-editor.png') });
	await group.getByRole('button', { name: 'Apply', exact: true }).click();
	await expect(summary).toContainText('OR Audio format is FLAC');
	await expect(button('Play Northern Sky')).toBeVisible();
	await expect(button('Play Homebound')).toBeVisible();
	await expect(button('Play Daybreak')).toBeVisible();
	await button('Clear filters').click();
	await expect(summary).toHaveCount(0);
	await expect(group.getByLabel('Value', { exact: true })).toHaveCount(0);
	await button('Add rule').click();
	await group.getByLabel('Value', { exact: true }).fill('Daybreak');
	await group.getByRole('button', { name: 'Apply', exact: true }).click();
	await expect(button('Play Daybreak')).toBeVisible();
	const stream = page.waitForRequest(server + '/api/v3/stream/local/3');
	await button('Play all').click();
	await stream;
	await button('Show play queue').click();
	await expect(page.locator('[data-part="play-queue"] strong')).toHaveText(['Daybreak']);
});
