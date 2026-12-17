import { fileURLToPath } from 'node:url';
import { openPlaylistActions } from './fixtures/playlistActions';
import {
	openRule,
	applyRule,
	favoriteRule,
	ratingRule,
	playlistOptions,
	trackLimit
} from './fixtures/playlistRules';
import { chooseOption } from './fixtures/inlineChoice';
import { expect, test, type Page } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { seedOfflineMusic } from './fixtures/offlineMusic';
import { repeatShuffleDraws } from './fixtures/shuffleDraws';
import { silentWav } from './fixtures/silentWav';

const server = 'https://smart.example/dn';
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
test('five-star jazz from a year range uses personal history before its limit, including on device', async ({
	page
}) => {
	await fixture(page);
	const songs = ['Played yesterday', 'Early recording', 'Rediscovered', 'Never played'].map(
		(title, i) => ({
			id: 'history' + i,
			title,
			year: i === 1 ? 1975 : 1998,
			genre: 'Jazz',
			album_title: 'Collection',
			artist_name: 'Band',
			art_missing: true
		})
	);
	let oldServer = false;
	await page.route(server + '/api/v3/library/tracks?**', async (r) => {
		const q = new URL(r.request().url()).searchParams;
		if (!q.has('include_play_stats') && q.get('limit') === '500')
			return r.fulfill({ json: { items: songs, total: songs.length, next: null } });
		if (!q.has('include_play_stats')) return r.fallback();
		expect(q.get('genre')).toBe('Jazz');
		expect(q.get('rating')).toBe('5');
		const second = q.get('after') === 'page two';
		const stats = {
			history0: { play_count: 2, last_played: Date.now() / 1000 - 86400 },
			history2: { play_count: 3, last_played: 10 }
		};
		return r.fulfill({
			json: {
				items: second ? songs.slice(2) : songs.slice(0, 2),
				total: 4,
				next: second ? null : 'page two',
				play_stats: oldServer ? undefined : stats
			}
		});
	});
	await localSignIn(page, server);
	await playlists(page);
	await seedOfflineMusic(
		page,
		server,
		'listener',
		false,
		songs.map((t) => ({
			origin: 'downloaded',
			track: {
				id: t.id,
				title: t.title,
				artist: 'Band',
				album: 'Collection',
				rating: 5,
				genre: 'Jazz',
				year: t.year,
				streamUrl: '/api/v3/stream/local/' + t.id
			}
		}))
	);
	await button(page, 'New playlist').click();
	await page
		.getByRole('dialog')
		.getByRole('button', { name: /^Smart playlist/ })
		.click();
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('Back in rotation');
	await ratingRule(dialog, 5, true);
	await openRule(dialog, 'Genre');
	await dialog.getByRole('button', { name: /Genre Choose/ }).click();
	await page.getByRole('button', { name: 'Jazz', exact: true }).click();
	await applyRule(dialog);
	await openRule(dialog, 'Release year');
	await chooseOption(dialog.getByLabel('Condition'), 'atLeast');
	await chooseOption(dialog.getByRole('combobox', { name: 'Release year' }), '1990');
	await applyRule(dialog);
	await openRule(dialog, 'Play count');
	await chooseOption(dialog.getByLabel('Condition'), 'atMost');
	await chooseOption(dialog.getByRole('combobox', { name: 'Play count' }), 'custom');
	await dialog.getByLabel('Custom value').fill('4');
	await applyRule(dialog);
	await openRule(dialog, 'Last played');
	await chooseOption(dialog.getByRole('combobox', { name: 'Time period' }), '90');
	await applyRule(dialog);
	await trackLimit(dialog, 2);
	await dialog.getByRole('button', { name: 'Create smart playlist', exact: true }).click();
	await button(page, 'Back in rotation').click();
	await expect(button(page, 'Play Rediscovered')).toBeVisible();
	await expect(button(page, 'Play Never played')).toBeVisible();
	await expect(button(page, 'Play Played yesterday')).toHaveCount(0);
	await button(page, 'Back to Playlists').click();
	oldServer = true;
	await button(page, 'Back in rotation').click();
	await expect(button(page, 'Play Rediscovered')).toBeVisible();
	await page.setViewportSize({ width: 320, height: 700 });
	const controls = page.getByRole('group', { name: 'Playlist controls' });
	await expect(controls.getByRole('button')).toHaveText(['Play', 'Shuffle', '', '']);
	await expect(controls.getByRole('button').nth(2)).toHaveAccessibleName('Refresh smart playlist');
	await expect(controls.getByRole('button').last()).toHaveAccessibleName('More playlist actions');
	const boxes = await controls.getByRole('button').evaluateAll((elements) =>
		elements.map((element) => {
			const { x, y, width, height } = element.getBoundingClientRect();
			return { right: x + width, center: y + height / 2 };
		})
	);
	expect(Math.max(...boxes.map((box) => box.right))).toBeLessThanOrEqual(320);
	expect(Math.max(...boxes.map((box) => box.center)) - Math.min(...boxes.map((box) => box.center))).toBeLessThan(2);
	const actions = await openPlaylistActions(page);
	await expect(actions.getByRole('button', { name: 'Pin to Home' })).toBeVisible();
	await actions.getByRole('button', { name: 'Edit smart playlist' }).click();
	await expect(page.getByRole('dialog', { name: 'Edit smart playlist' })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(page.getByRole('dialog', { name: 'Edit smart playlist' })).toHaveCount(0);
	await button(page, 'Refresh smart playlist').click();
	await expect(page.getByRole('alert')).toContainText('Update your DN server');
	await expect(button(page, 'Play Never played')).toBeVisible();
	await seedOfflineMusic(page, server, 'listener', true, []);
	await expect(page.getByRole('heading', { name: 'Back in rotation' })).toBeVisible();
	await expect(button(page, 'Play Never played')).toBeVisible();
	await expect(button(page, 'Play Played yesterday')).toHaveCount(0);
});
async function playlists(page: Page) {
	await button(page, 'Library').click();
	await button(page, 'Browse Playlists').click();
	await expect(button(page, 'New playlist')).toBeVisible();
}
async function fixture(page: Page, automaticArtwork = false) {
	let user = 'listener',
		version = 1;
	const queries: URLSearchParams[] = [],
		playlistWrites: string[] = [];
	await page.route(server + '/api/v3/**', async (r) => {
		const req = r.request(),
			url = new URL(req.url()),
			path = url.pathname.slice('/dn/api/v3'.length);
		if (path === '/auth/providers') return r.fulfill({ json: { local: true, oidc: false } });
		if (path === '/auth/login') {
			user = req.postDataJSON().username;
			return r.fulfill({ json: { token: 'fixture-' + user } });
		}
		expect(req.headers().authorization).toBe('Bearer fixture-' + user);
		if (path === '/me')
			return r.fulfill({
				json: { id: user, display_name: 'Listener', role: 'user' }
			});
		if (path === '/library/stats')
			return r.fulfill({ json: { format_breakdown: { flac: 3 }, total_tracks: 3 } });
		if (path === '/library/tracks' && url.searchParams.has('rating')) {
			queries.push(url.searchParams);
			const items = ['North Star', 'North Coast', 'North Wind']
				.slice(0, Number(url.searchParams.get('limit')))
				.map((title, i) => ({
					title: version === 1 ? title : title + ' Live',
					id: 't' + i,
					album_id: automaticArtwork ? 'album-' + i : 'album',
					album_title: automaticArtwork ? 'Dawn ' + i : 'Dawn',
					artist_name: 'North',
					favorite: true,
					art_missing: !automaticArtwork,
					cover_available: automaticArtwork
				}));
			return r.fulfill({ json: { items, next: 'more', total: 75000 } });
		}
		if (path.startsWith('/playlists') && req.method() !== 'GET') playlistWrites.push(req.method());
		if (await emptyBoardRead(r)) return;
		return r.fulfill({ status: 404 });
	});
	return {
		queries,
		playlistWrites,
		updateCatalog: () => {
			version++;
		}
	};
}
async function create(page: Page) {
	await button(page, 'New playlist').click();
	await page
		.getByRole('dialog')
		.getByRole('button', { name: /^Smart playlist/ })
		.click();
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('Night driving');
	await openRule(dialog, 'Search text');
	await dialog.getByLabel('Contains').fill('North');
	await applyRule(dialog);
	await favoriteRule(dialog);
	await ratingRule(dialog, 4, true);
	await openRule(dialog, 'File format');
	await dialog.getByRole('button', { name: /File format Choose/ }).click();
	await page.getByRole('button', { name: 'FLAC', exact: true }).click();
	await page.getByRole('button', { name: 'Done', exact: true }).click();
	await applyRule(dialog);
	await playlistOptions(dialog);
	await chooseOption(dialog.getByLabel('Playlist sort', { exact: true }), 'album');
	await chooseOption(dialog.getByLabel('Sort direction'), 'desc');
	await trackLimit(dialog, 2);
	await dialog.getByRole('button', { name: 'Create smart playlist', exact: true }).click();
	await expect(button(page, 'Night driving')).toBeVisible();
}
async function edit(page: Page, name: string) {
	await button(page, 'More options for ' + name).click();
	await page.getByRole('dialog').getByRole('button', { name: 'Edit smart playlist' }).click();
	return page.getByRole('dialog');
}

test('delete a smart playlist directly from its actions without deleting any DN songs', async ({ page }) => {
	const env = await fixture(page);
	await localSignIn(page, server);
	await playlists(page);
	await create(page);
	const remove = page.getByRole('dialog').getByRole('button', { name: 'Delete playlist' });
	await button(page, 'More options for Night driving').click();
	await remove.click();
	await expect(page.getByRole('dialog')).toContainText('from this device?');
	await button(page, 'Cancel').click();
	await button(page, 'Night driving').click();
	const actions = await openPlaylistActions(page);
	await actions.getByRole('button', { name: 'Delete playlist' }).click();
	await remove.click();
	await expect(page.getByText('No matching playlists.')).toBeVisible();
	expect(env.playlistWrites).toEqual([]);
});

test('New playlist carries its name to a full-screen rule editor and previews library matches before saving', async ({
	page
}) => {
	const env = await fixture(page);
	await localSignIn(page, server);
	await playlists(page);
	await button(page, 'New playlist').click();
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('Try filters');
	await dialog.getByRole('button', { name: /^Smart playlist/ }).click();
	await expect(dialog).toHaveAccessibleName('Smart playlist');
	expect((await dialog.boundingBox())?.height).toBe(page.viewportSize()!.height);
	await expect(dialog.getByLabel('Playlist name')).toHaveValue('Try filters');
	await ratingRule(dialog, 4, true);
	await trackLimit(dialog, 2);
	await dialog.getByRole('button', { name: 'Preview matching tracks' }).click();
	await expect(dialog.getByRole('region', { name: 'Matching tracks' })).toContainText('North Star');
	await dialog.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(dialog).toHaveAccessibleName('New playlist');
	await expect(dialog.getByLabel('Playlist name')).toHaveValue('Try filters');
	await dialog.getByRole('button', { name: /^Smart playlist/ }).click();
	await expect(dialog.getByRole('button', { name: 'Rating is at least 4 stars' })).toBeVisible();
	await dialog.getByRole('button', { name: 'Cancel' }).click();
	await expect(button(page, 'Try filters')).toHaveCount(0);
	expect(env.playlistWrites).toEqual([]);
});

test('shuffling a saved smart playlist after closing the app gives a fresh order for the same matches', async ({
	context
}) => {
	await repeatShuffleDraws(context);
	let previous: string[] = [];
	for (let i = 0; i < 2; i++) {
		const app = await context.newPage();
		await fixture(app);
		await app.route(server + '/api/v3/stream/local/**', (r) =>
			r.fulfill({ contentType: 'audio/wav', body: silentWav() })
		);
		await localSignIn(app, server);
		await playlists(app);
		if (i === 0) await create(app);
		await button(app, 'Night driving').click();
		await button(app, 'Shuffle all').click();
		await expect(button(app, 'Restore original order')).toHaveAttribute('aria-pressed', 'true');
		await button(app, 'Show play queue').click();
		const rows = app.locator('[data-part=play-queue] strong');
		await expect(rows).toHaveCount(2);
		const order = await rows.allTextContents();
		expect([...order].sort()).toEqual(['North Coast', 'North Star']);
		if (i > 0) expect(order).not.toEqual(previous);
		previous = order;
		await button(app, 'Restore original order').click();
		await expect(rows).toHaveText(['North Star', 'North Coast']);
		await app.close();
	}
});

test('a smart playlist evaluates the current DN filters and limit and keeps account-scoped edits on this device', async ({
	page
}) => {
	const env = await fixture(page);
	await localSignIn(page, server);
	await playlists(page);
	await create(page);
	await button(page, 'Night driving').click();
	await expect(button(page, 'Play North Star')).toBeVisible();
	await expect(button(page, 'Play North Coast')).toBeVisible();
	await expect(button(page, 'Play North Wind')).toHaveCount(0);
	expect(env.queries).toHaveLength(1);
	expect(Object.fromEntries(env.queries[0])).toMatchObject({
		q: 'North',
		limit: '2',
		rating: '4',
		rating_mode: 'at_least',
		favorites: 'true',
		formats: 'flac',
		format_mode: 'with',
		sort: 'album',
		order: 'desc'
	});
	await button(page, 'Back to Playlists').click();
	env.updateCatalog();
	await page.clock.setFixedTime(new Date(Date.now() + 20 * 60_000));
	let release!: () => void;
	const waiting = new Promise<void>((resolve) => (release = resolve));
	const refresh = server + '/api/v3/library/tracks?**';
	await page.route(refresh, async (route) => {
		if (new URL(route.request().url()).searchParams.has('rating')) await waiting;
		return route.fallback();
	});
	const request = page.waitForRequest((req) => new URL(req.url()).searchParams.has('rating'));
	await button(page, 'Night driving').click();
	try {
		await request;
		await expect(button(page, 'Play North Star')).toBeVisible();
		await expect(page.getByText('Finding matching tracks…')).toHaveCount(0);
	} finally {
		release();
	}
	await expect(button(page, 'Play North Star Live')).toBeVisible();
	await button(page, 'Back to Playlists').click();
	let modal = await edit(page, 'Night driving');
	await modal.getByLabel('Playlist name').fill('Night drive live');
	await trackLimit(modal, 1);
	await modal.getByRole('button', { name: 'Save playlist' }).click();
	await button(page, 'Night drive live').click();
	await expect(button(page, 'Play North Star Live')).toBeVisible();
	await expect(button(page, 'Play North Coast Live')).toHaveCount(0);
	expect(env.queries).toHaveLength(3);
	await localSignIn(page, server, 'another-listener');
	await playlists(page);
	await expect(page.getByText('No matching playlists.')).toBeVisible();
	await localSignIn(page, server);
	await playlists(page);
	modal = await edit(page, 'Night drive live');
	await modal.getByRole('button', { name: 'Delete smart playlist' }).click();
	await modal.getByRole('button', { name: 'Cancel' }).click();
	await expect(modal.getByLabel('Playlist name')).toHaveValue('Night drive live');
	await modal.getByRole('button', { name: 'Delete smart playlist' }).click();
	await modal.getByRole('button', { name: 'Delete playlist', exact: true }).click();
	await expect(page.getByText('No matching playlists.')).toBeVisible();
	expect(env.playlistWrites).toEqual([]);
});

test('in airplane mode an old download needs a confirmed rule match and known metadata takes precedence', async ({
	page
}) => {
	const env = await fixture(page);
	await localSignIn(page, server);
	await playlists(page);
	await create(page);
	await button(page, 'Night driving').click();
	await expect(button(page, 'Play North Star')).toBeVisible();
	await button(page, 'Back to Playlists').click();
	// Version 1 saved audio, before DN Mobile retained rating and format with the file.
	await page.evaluate(async (server) => {
		const db = await new Promise<IDBDatabase>((yes, no) => {
			const req = indexedDB.open('dn.mobile.offline.v1');
			req.onsuccess = () => yes(req.result);
			req.onerror = () => no(req.error);
		});
		try {
			const tx = db.transaction('tracks', 'readwrite'),
				scope = JSON.stringify([server, 'listener']);
			for (const [id, title, details] of [
				['t0', 'North Star', {}],
				['t1', 'North Coast', { rating: 1 }],
				['unknown', 'North Wind', {}]
			] as const) {
				tx.objectStore('tracks').put({
					scope,
					id,
					track: {
						id,
						title,
						artist: 'North',
						album: 'Dawn',
						streamUrl: '/api/v3/stream/local/' + id,
						...details
					},
					audio: new Blob(['fixture']),
					pinned: true,
					used: Date.now(),
					bytes: 7
				});
			}
			await new Promise<void>((yes, no) => {
				tx.oncomplete = () => yes();
				tx.onabort = () => no(tx.error);
			});
		} finally {
			db.close();
		}
	}, server);
	await button(page, 'Back to Library').click();
	await page.context().setOffline(true);
	await button(page, 'Browse Playlists').click();
	await button(page, 'Night driving').click();
	await expect(button(page, 'Play North Star')).toBeVisible();
	await expect(button(page, 'Play North Coast')).toHaveCount(0);
	await expect(button(page, 'Play North Wind')).toHaveCount(0);
	expect(env.queries).toHaveLength(1);
});

test('rule groups keep their scope, cancel discards an edit, and new playlists use 10,000 tracks', async ({
	page
}) => {
	await fixture(page);
	let finishIndex!: () => void;
	const lastPage = new Promise<void>((resolve) => {
		finishIndex = resolve;
	});
	await page.route(server + '/api/v3/library/tracks?**', async (route) => {
		const q = new URL(route.request().url()).searchParams;
		if (q.get('limit') !== '500') return route.fallback();
		if (q.get('after') === 'more genres') {
			await lastPage;
			return route.fulfill({ json: { items: [{ genre: 'Punk' }], total: 2, next: null } });
		}
		return route.fulfill({ json: { items: [{ genre: 'Rock' }], total: 2, next: 'more genres' } });
	});
	await localSignIn(page, server);
	await playlists(page);
	await button(page, 'New playlist').click();
	const dialog = page.locator('dialog[open]');
	await dialog.getByRole('button', { name: /^Smart playlist/ }).click();
	await dialog.getByLabel('Playlist name').fill('Five-star rock');
	await expect(dialog.locator('summary')).toContainText('Up to 10,000 tracks');
	await ratingRule(dialog, 5);
	await dialog.getByRole('button', { name: 'Add group', exact: true }).click();
	await dialog.getByRole('searchbox', { name: 'Find a rule' }).fill('gen');
	await dialog.getByRole('button', { name: 'Genre', exact: true }).click();
	await dialog.getByRole('button', { name: /Genre Choose/ }).click();
	await page.getByRole('searchbox', { name: 'Search choices' }).fill('ro');
	await expect(page.getByRole('button', { name: 'Punk', exact: true })).toHaveCount(0);
	await expect(button(page, 'Rock')).toBeVisible();
	finishIndex();
	await button(page, 'Rock').click();
	await applyRule(dialog);
	const group = dialog.locator('.rule-group.nested');
	await expect(group.getByRole('combobox')).toHaveAttribute('data-value', 'any');
	await group.getByRole('button', { name: 'Add rule', exact: true }).click();
	await dialog.getByRole('button', { name: 'Genre', exact: true }).click();
	await dialog.getByRole('button', { name: /Genre Choose/ }).click();
	await button(page, 'Punk').click();
	await applyRule(dialog);
	await expect(group.getByRole('button', { name: 'Genre is Punk' })).toBeVisible();
	await dialog.getByRole('button', { name: 'Create smart playlist', exact: true }).click();
	await expect(button(page, 'Five-star rock')).toBeVisible();
	await edit(page, 'Five-star rock');
	await dialog.getByRole('button', { name: 'Genre is Punk' }).click();
	await dialog.getByRole('button', { name: 'Genre Punk' }).click();
	await page.getByRole('searchbox', { name: 'Search choices' }).fill('Secondary tag');
	await button(page, 'Use exact genre “Secondary tag”').click();
	await applyRule(dialog);
	await expect(group.getByRole('button', { name: 'Genre is Secondary tag' })).toBeVisible();
	await dialog.getByRole('button', { name: 'Genre is Secondary tag' }).click();
	await dialog.getByRole('button', { name: 'Remove rule', exact: true }).click();
	await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
	await edit(page, 'Five-star rock');
	await expect(group.getByRole('button', { name: 'Genre is Punk' })).toBeVisible();
	await expect(dialog.getByRole('button', { name: 'Rating is 5 stars' })).toBeVisible();
	await group.getByRole('button', { name: 'Remove group' }).click();
	await dialog.getByRole('button', { name: 'Remove', exact: true }).click();
	await dialog.getByRole('button', { name: 'Save playlist', exact: true }).click();
	await edit(page, 'Five-star rock');
	await expect(dialog.getByRole('button', { name: 'Rating is 5 stars' })).toBeVisible();
	await expect(group).toHaveCount(0);
});

test('smart playlist artwork stays on the device and resets to the matching albums from the library menu', async ({
	page
}) => {
	const env = await fixture(page, true);
	await mockAlbumArtwork(page);
	await localSignIn(page, server);
	await playlists(page);
	await create(page);
	await button(page, 'Night driving').click();
	const artwork = button(page, 'Change playlist artwork');
	await expect(artwork.locator('.collage img')).toHaveCount(4);
	expect(new Set(await artwork.locator('.collage img').evaluateAll((images) =>
		images.map((element) => (element as HTMLImageElement).src)
	))).toHaveProperty('size', 2);
	await artwork.click();
	const chooser = page.getByRole('dialog', { name: 'Playlist artwork' });
	await expect(
		chooser.getByRole('button', { name: 'Choose artwork on this device' })
	).toBeVisible();
	const png = await page.evaluate(() => {
		const canvas = document.createElement('canvas');
		canvas.width = canvas.height = 8;
		canvas.getContext('2d')!.fillRect(0, 0, 8, 8);
		return canvas.toDataURL('image/png').split(',')[1];
	});
	await chooser.locator('input[type=file]').setInputFiles({
		name: 'cover.png',
		mimeType: 'image/png',
		buffer: Buffer.from(png, 'base64')
	});
	await expect(chooser).toHaveCount(0);
	await expect(button(page, 'Change playlist artwork').locator('img')).toHaveAttribute(
		'src',
		/^data:image\//
	);
	await button(page, 'Back to Playlists').click();
	await button(page, 'More options for Night driving').click();
	await button(page, 'Use automatic artwork').click();
	await expect(button(page, 'Night driving').locator('.collage img')).toHaveCount(4);
	await button(page, 'Night driving').click();
	await expect(artwork.locator('.collage img')).toHaveCount(4);
	expect(env.playlistWrites).toEqual([]);
});

async function mockAlbumArtwork(page: Page) {
	await page.route(/\/api\/v3\/library\/albums\/[^/]+\/artwork(?:\?|$)/, (route) => {
		const album = new URL(route.request().url()).pathname.split('/').at(-2);
		const file = album === 'album-0' || album === 'first-album' ? 'tidal-memory' : 'walnut-veneer';
		const path = fileURLToPath(new URL('../src/lib/player/' + file + '.webp', import.meta.url));
		return route.fulfill({ contentType: 'image/webp', path });
	});
}

test('DN 3.4 rating playlists can pin to Home and play matches across cursor pages', async ({ page }) => {
	await fixture(page);
	await mockAlbumArtwork(page);
	const lists: { id: string; name: string; min_rating: number }[] = [];
	await page.route(server + '/api/v3/smart-playlists', route => {
		if (route.request().method() === 'POST') {
			const input = route.request().postDataJSON();
			expect(input).toEqual({ name: 'Shared stars', min_rating: 5 });
			lists.push({ id: 'my-stars', ...input });
			return route.fulfill({ status: 201, json: lists[0] });
		}
		return route.fulfill({ json: lists });
	});
	await page.route(server + '/api/v3/smart-playlists/my-stars/tracks?**', route => {
		const second = new URL(route.request().url()).searchParams.get('cursor') === 'next + page';
		return route.fulfill({ json: { items: [{ id: second ? 'b' : 'a', title: second ? 'Encore' : 'Opening',
			artist_name: 'Band', album_id: second ? 'second-album' : 'first-album',
			art_missing: false, cover_available: true }], next_cursor: second ? null : 'next + page' } });
	});
	await localSignIn(page, server);
	await playlists(page);
	await button(page, 'New playlist').click();
	const dialog = page.getByRole('dialog');
	await dialog.getByRole('button', { name: /Smart playlist/ }).click();
	await dialog.getByLabel('Playlist name').fill('Shared stars');
	await ratingRule(dialog, 5, true);
	await playlistOptions(dialog);
	await dialog.getByLabel('Sync with DroppedNeedle').check();
	await button(page, 'Create smart playlist').click();
	await page.route(server + '/api/v3/smart-playlists/my-stars', route => {
		if (route.request().method() === 'GET') return route.fulfill({ json: lists[0] });
		if (route.request().method() === 'DELETE') {
			lists.splice(0);
			return route.fulfill({ status: 204 });
		}
		expect(route.request().method()).toBe('PUT');
		Object.assign(lists[0], route.request().postDataJSON());
		return route.fulfill({ json: lists[0] });
	});
	await edit(page, 'Shared stars');
	// A second client edits the threshold while this phone has a rename in progress.
	lists[0].min_rating = 3;
	await dialog.getByLabel('Playlist name').fill('Account stars');
	await dialog.getByRole('button', { name: 'Save playlist' }).click();
	await expect.poll(() => lists[0]).toEqual({id:'my-stars', name:'Account stars', min_rating:3});
	await button(page, 'Account stars').click();
	await expect(button(page, 'Play Opening')).toBeVisible();
	await expect(button(page, 'Play Encore')).toBeVisible();
	await expect(page.locator('.playlist-heading .collage img')).toHaveCount(4);
	const actions = await openPlaylistActions(page);
	await actions.getByRole('button', { name: 'Pin to Home', exact: true }).click();
	await button(page, 'Home').click();
	const pin = page.getByRole('region', { name: 'Pinned to Home' })
		.getByRole('button', { name: /^Account stars/ });
	await expect(pin.locator('.collage img')).toHaveCount(4);
	await pin.click();
	await expect(button(page, 'Play Encore')).toBeVisible();
	const pinnedActions = await openPlaylistActions(page);
	await pinnedActions.getByRole('button', { name: 'Unpin from Home', exact: true }).click();
	await page.route(server + '/api/v3/stream/local/**', r => r.fulfill({ contentType: 'audio/wav', body: silentWav() }));
	const audio = page.waitForResponse(r => r.url().includes('/stream/local/b') && r.ok());
	await button(page, 'Play Encore').click();
	await audio;
	await page.reload();
	await localSignIn(page, server);
	await playlists(page);
	await button(page, 'More options for Account stars').click();
	await dialog.getByRole('button', {name: 'Delete playlist'}).click();
	await expect(dialog).toContainText('from DroppedNeedle?');
	await dialog.getByRole('button', { name: 'Cancel' }).click();
	await edit(page, 'Account stars');
	await dialog.getByRole('button', {name: 'Delete playlist'}).click();
	await expect(dialog).toContainText('from DroppedNeedle?');
	await dialog.getByRole('button', {name: 'Delete playlist'}).click();
	await expect(button(page, 'Account stars')).toHaveCount(0);
});

test('regular playlists remain visible while DN rating playlists are unavailable', async ({ page }) => {
	await fixture(page);
	await page.route(server + '/api/v3/playlists', route => route.fulfill({ json: { playlists: [
		{ id: 'p1', name: 'Road trip', is_owner: true, is_redacted: false, cover_urls: [], track_count: 0 }
	] } }));
	let available = false;
	await page.route(server + '/api/v3/smart-playlists', route => available
		? route.fulfill({ json: [{ id: 's1', name: 'Five stars', min_rating: 5 }] })
		: route.fulfill({ status: 503 }));
	await localSignIn(page, server);
	await playlists(page);
	await expect(button(page, 'Road trip')).toBeVisible();
	await expect(page.getByText('Could not load DN rating playlists.')).toBeVisible();
	available = true;
	await button(page, 'Retry').click();
	await expect(button(page, 'Five stars')).toBeVisible();
	await expect(page.getByText('Could not load DN rating playlists.')).toHaveCount(0);
});

test('sharing is opt-in and richer smart rules stay on the device', async ({page}) => {
	await fixture(page);
	let sharedWrites = 0;
	await page.route(server + '/api/v3/smart-playlists', route => {
		if (route.request().method() !== 'GET') sharedWrites++;
		return route.fulfill({ json: [] });
	});
	await localSignIn(page, server);
	await playlists(page);
	await button(page, 'New playlist').click();
	const dialog = page.getByRole('dialog');
	await dialog.getByRole('button', {name:/Smart playlist/}).click();
	await dialog.getByLabel('Playlist name').fill('Local favorites');
	await ratingRule(dialog, 4, true);
	await playlistOptions(dialog);
	await expect(dialog.getByLabel('Sync with DroppedNeedle')).not.toBeChecked();
	await dialog.getByLabel('Sync with DroppedNeedle').check();
	await favoriteRule(dialog);
	await expect(button(page, 'Create smart playlist')).toBeDisabled();
	await button(page, 'Keep on this device').click();
	await button(page, 'Create smart playlist').click();
	await expect(button(page, 'Local favorites')).toBeVisible();
	expect(sharedWrites).toBe(0);
});

test('a conflicting rename leaves the web edit intact and refreshes the library', async ({page}) => {
	await fixture(page);
	const list = {id:'s1', name:'Old title', min_rating:4};
	let writes = 0;
	await page.route(server + '/api/v3/smart-playlists', r => r.fulfill({json:[list]}));
	await page.route(server + '/api/v3/smart-playlists/s1', r => {
		if(r.request().method() !== 'GET') writes++;
		return r.fulfill({json:list});
	});
	await localSignIn(page, server);
	await playlists(page);
	await edit(page, 'Old title');
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('Phone title');
	list.name = 'Web title';
	await dialog.getByRole('button', {name:'Save playlist'}).click();
	await expect(dialog.getByRole('alert')).toContainText('Reopen');
	expect(writes).toBe(0);
	await page.keyboard.press('Escape');
	await expect(button(page, 'Web title')).toBeVisible();

	await edit(page, 'Web title');
	Object.assign(list, { rules: [{ field: 'genre', value: 'jazz' }] });
	await dialog.getByLabel('Playlist name').fill('Another title');
	await dialog.getByRole('button', {name:'Save playlist'}).click();
	await expect(dialog.getByRole('alert')).toContainText('Reopen it in DroppedNeedle');
	expect(writes).toBe(0);
});

test('save and edit a live playlist from a track filter on an older WebView', async ({page}) => {
	const pageErrors: string[] = [];
	page.on('pageerror', (error) => pageErrors.push(error.message));
	await page.addInitScript(() => {
		Reflect.deleteProperty(Array.prototype, 'at');
		Reflect.deleteProperty(Crypto.prototype, 'randomUUID');
		Reflect.deleteProperty(window, 'structuredClone');
	});
	await fixture(page);
	const songs = [
		{id:'one', title:'Night Sky', artist_name:'Sol', year:1999},
		{id:'two', title:'Daybreak', artist_name:'Luna', year:2020},
		{id:'three', title:'Noon', artist_name:'Luna', year:1980}
	];
	await page.route(server + '/api/v3/library/tracks?**', route => {
		const second = new URL(route.request().url()).searchParams.has('after');
		return route.fulfill({json:{items:(second ? songs.slice(1) : songs.slice(0,1)).map(s => ({...s, art_missing:true})),
			next:second ? null : 'next', total:songs.length}});
	});
	await localSignIn(page, server);
	await button(page,'Library').click();
	await button(page,'Browse Tracks').click();
	await button(page,'Collection filters').click();
	await button(page,'Add rule').click();
	await chooseOption(page.getByLabel('Field', {exact:true}), 'artist');
	await page.getByLabel('Value',{exact:true}).fill('luna');
	await button(page,'Apply').click();
	await button(page,'Save as smart playlist').click();
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('From the track filter');
	await expect(dialog.getByText(/Artist contains/).first()).toBeVisible();
	await dialog.getByRole('button',{name:'Create smart playlist'}).click();
	await expect(dialog).toHaveCount(0);
	await expect(button(page,'Play Daybreak')).toBeVisible();
	songs.push({id:'four', title:'Moonrise',artist_name:'Luna',year:2022});
	await page.reload();
	await localSignIn(page,server);
	await playlists(page);
	await button(page,'From the track filter').click();
	await expect(button(page,'Play Moonrise')).toBeVisible();
	await expect(button(page,'Play Night Sky')).toHaveCount(0);
	await page.reload();
	await localSignIn(page,server);
	await playlists(page);
	await edit(page,'From the track filter');
	await expect(dialog.getByText(/Artist contains/).first()).toBeVisible();
	await dialog.getByRole('button',{name:/Artist contains/}).click();
	await dialog.getByLabel('Value',{exact:true}).fill('sol');
	await expect(dialog.getByRole('button',{name:'Save playlist'})).toBeDisabled();
	await dialog.getByRole('button',{name:'Apply',exact:true}).click();
	await dialog.getByRole('button',{name:'Save playlist'}).click();
	await button(page,'From the track filter').click();
	await expect(button(page,'Play Night Sky')).toBeVisible();
	await expect(button(page,'Play Moonrise')).toHaveCount(0);
	expect(pageErrors).toEqual([]);
});

test('a rating filter can opt into DN sync from playlist options', async ({page}) => {
	await fixture(page);
	const writes: unknown[] = [];
	await page.route(server + '/api/v3/smart-playlists', route => {
		if (route.request().method() === 'POST') {
			const input = route.request().postDataJSON();
			writes.push(input);
			return route.fulfill({status:201, json:{id:'from-filter', ...input}});
		}
		return route.fulfill({json:[]});
	});
	await localSignIn(page, server);
	await button(page,'Library').click();
	await button(page,'Browse Tracks').click();
	await button(page,'Collection filters').click();
	await button(page,'4 stars').click();
	await button(page,'Save as smart playlist').click();
	const dialog = page.getByRole('dialog');
	await dialog.getByLabel('Playlist name').fill('Four stars and up');
	await expect(dialog.getByLabel('Sync with DroppedNeedle')).toBeHidden();
	await playlistOptions(dialog);
	await dialog.getByLabel('Sync with DroppedNeedle').check();
	await dialog.getByRole('button',{name:'Create smart playlist'}).click();
	await expect.poll(() => writes).toEqual([{name:'Four stars and up', min_rating:4}]);
});
