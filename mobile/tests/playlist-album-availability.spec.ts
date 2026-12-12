import { choosePlaylistAction, openPlaylistActions } from './fixtures/playlistActions';
import { chooseOption } from './fixtures/inlineChoice';
import { expect, test, type Locator, type Page } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { touchRange } from './fixtures/touchRange';
import { localSignIn } from './fixtures/localSignIn';
import { seedOfflineMusic } from './fixtures/offlineMusic';
import { silentWav } from './fixtures/silentWav';
import { repeatShuffleDraws } from './fixtures/shuffleDraws';
import type { OfflineOrigin } from '../src/lib/offline/tracks';

const server = 'https://partial-collection.example';
const secondServer = 'https://partial-mirror.example';
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const album = {
	id: 'paper',
	title: 'Paper worlds',
	artist_name: 'Ada',
	art_missing: true,
	track_count: 4
};
const songs = ['Dawn', 'Noon', 'Dusk', 'Night'].map((title, index) => ({
	id: 'file-' + index,
	title,
	artist: 'Ada',
	album: album.title,
	albumId: album.id,
	artistId: 'ada',
	trackNumber: index + 1,
	streamUrl: '/api/v3/stream/local/file-' + index
}));
const saved = songs.slice(0, 3).map((track, i) => ({
	track,
	origin: (['downloaded', 'automatic', 'cached'] as OfflineOrigin[])[i]
}));
const playlist = {
	id: 'repeat',
	name: 'On repeat',
	is_owner: true,
	can_edit: true,
	can_delete: true,
	is_redacted: false,
	cover_urls: [],
	track_count: 5
};
async function connect(
	page: Page,
	totals: Record<string, number> = {},
	membership = [0, -1, 1, 3, 0]
) {
	await page.setViewportSize({ width: 320, height: 780 });
	const paths: string[] = [],
		attempts: string[] = [],
		edits: { track_id: string; new_position: number }[] = [];
	const summary = { ...playlist, track_count: membership.length };
	const entries = membership.map((n, i) => ({
		id: 'e' + i,
		track_name: songs[n]?.title ?? 'Remote interlude',
		artist_name: 'Ada',
		album_name: album.title,
		source_type: n < 0 ? 'plex' : 'local',
		track_source_id: n < 0 ? 'remote' : songs[n].id,
		library_file_id: n < 0 ? null : songs[n].id
	}));
	let blocked = false,
		owner = 'listener';
	const fixtureURL = (url: URL) =>
		[server, secondServer].includes(url.origin) && url.pathname.startsWith('/api/v3/');
	await page.route(fixtureURL, async (route) => {
		const path = new URL(route.request().url()).pathname.slice(7),
			send = (data: unknown) => route.fulfill({ json: data });
		if (path === '/auth/providers') return send({ local: true, oidc: false });
		if (path === '/auth/login') {
			owner = route.request().postDataJSON().username;
			return send({ token: 'fixture' });
		}
		if (path === '/me') return send({ id: owner, display_name: 'Listener', role: 'user' });
		if (blocked) {
			attempts.push(path);
			return route.abort();
		}
		paths.push(path);
		if (path === '/library/albums')
			return send({
				items: [{ ...album, track_count: totals[owner] ?? album.track_count }],
				total: 1,
				next: null
			});
		if (path === '/library/albums/match/paper')
			return send({
				items: songs.map((t) => ({
					id: t.id,
					title: t.title,
					artist_name: t.artist,
					album_title: t.album,
					album_id: t.albumId,
					disc_number: 1,
					track_number: t.trackNumber,
					art_missing: true
				})),
				total: 4,
				limit: 200,
				offset: 0
			});
		if (path === '/playlists') return send({ playlists: [summary] });
		if (path === '/playlists/repeat') return send({ ...summary, tracks: entries });
		if (path === '/playlists/repeat/tracks/reorder') {
			const edit = route.request().postDataJSON();
			edits.push(edit);
			const from = entries.findIndex((e) => e.id === edit.track_id);
			entries.splice(edit.new_position, 0, ...entries.splice(from, 1));
			return send({ status: 'ok', message: 'Moved', new_position: edit.new_position });
		}
		if (path === '/ratings/lookup') return send({ artists: {}, albums: {}, tracks: {} });
		if (path.endsWith('/lyrics')) return send({ lines: [] });
		if (path.startsWith('/stream/local/'))
			return route.fulfill({ contentType: 'audio/wav', body: silentWav() });
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await localSignIn(page, server);
	await seedOfflineMusic(page, server, 'listener', false, saved);
	await button(page, 'Library').click();
	return {
		paths,
		attempts,
		edits,
		block: () => {
			blocked = true;
		}
	};
}
test('Weekly Mix uses only matching local files to recover omitted durations', async ({ page }) => {
	await connect(page);
	const rows = [0, 1, 2].map((n) => ({
		id: 'weekly-' + n,
		track_name: songs[n].title,
		artist_name: 'Ada',
		album_name: album.title,
		album_id: 'release-group',
		track_number: n + 1,
		disc_number: 1,
		source_type: 'local',
		library_file_id: songs[n].id,
		duration: n === 2 ? 185 : null
	}));
	await page.route(server + '/api/v3/playlists/repeat', (route) =>
		route.fulfill({ json: { ...playlist, kind: 'weekly_mix', track_count: 3, tracks: rows } })
	);
	await page.route(server + '/api/v3/library/resolve-tracks', (route) => {
		expect(route.request().postDataJSON().items).toEqual([
			{ release_group_mbid: 'release-group', track_number: 1, disc_number: 1 },
			{ release_group_mbid: 'release-group', track_number: 2, disc_number: 1 }
		]);
		return route.fulfill({
			json: {
				items: [
					{ source: 'local', track_source_id: songs[0].id, duration: 177, format: 'flac' },
					{ source: 'local', track_source_id: 'different-edition', duration: 369 }
				]
			}
		});
	});
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await expect(page.locator('[data-entry="weekly-0"]')).toContainText('2:57');
	await expect(page.locator('[data-entry="weekly-1"]')).not.toContainText('6:09');
	await expect(page.locator('[data-entry="weekly-2"]')).toContainText('3:05');
});

const availability = (page: Page) =>
	page.getByRole('combobox', { name: 'Track availability', exact: true });
async function queue(page: Page) {
	await button(page, 'Show play queue').click();
	return page.locator('[data-part=play-queue]');
}

test('a regular playlist opened from a Home pin keeps its actions inside a narrow phone', async ({
	page
}) => {
	await connect(page);
	await page.setViewportSize({ width: 320, height: 650 });
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await choosePlaylistAction(page, 'Pin to Home');
	await button(page, 'Home').click();
	const pins = page.getByRole('region', { name: 'Pinned to Home' });
	await pins.getByRole('button', { name: /On repeat/ }).click();
	await expect(page.getByRole('heading', { name: playlist.name })).toBeVisible();
	const main = page.locator('main');
	async function expectActionsToFit(names: string[]) {
		for (const name of names) {
			const action = button(page, name);
			await expect(action).toBeVisible();
			const bounds = (await action.boundingBox())!;
			expect(bounds.x).toBeGreaterThanOrEqual(0);
			expect(bounds.x + bounds.width).toBeLessThanOrEqual(320);
		}
		expect(await main.evaluate((el) => el.scrollWidth - el.clientWidth)).toBe(0);
	}
	await expectActionsToFit(['Play playlist', 'Shuffle playlist', 'More playlist actions']);
	const row = page.getByRole('group', { name: 'Playlist controls' });
	await expect(row.getByRole('button')).toHaveText(['Play', 'Shuffle', '']);
	const boxes = await row.getByRole('button').evaluateAll((elements) =>
		elements.map((element) => element.getBoundingClientRect().y + element.clientHeight / 2)
	);
	expect(Math.max(...boxes) - Math.min(...boxes)).toBeLessThan(2);
	await expect(button(page, 'Export playlist')).toHaveCount(0);
	const more = await openPlaylistActions(page);
	for (const name of ['Unpin from Home', 'Export playlist', 'Edit playlist', 'Rename', 'Share playlist', 'Delete playlist'])
		await expect(more.getByRole('button', { name, exact: true })).toBeVisible();
	await more.getByRole('button', { name: 'Edit playlist', exact: true }).click();
	await expect(page.getByText('Editing the full playlist order.')).toBeVisible();
	await choosePlaylistAction(page, 'Done editing');
	const scroll = await main.evaluate((el) => {
		el.scrollTo(el.scrollWidth, el.scrollHeight);
		return { left: el.scrollLeft, top: el.scrollTop };
	});
	expect(scroll.left).toBe(0);
	expect(scroll.top).toBeGreaterThan(0);
	await button(page, 'Back to Home').click();
	await expect(pins).toBeVisible();
});

test('a fresh shuffle from the playlist, its menu or a selection survives closing the app and keeps repeated entries', async ({
	context
}) => {
	await repeatShuffleDraws(context);
	// The playlist detail renders its first 50 entries. Shuffle includes the rest as well.
	const membership = [...Array.from({ length: 54 }, (_, i) => i % songs.length), -1, 0];
	const original = membership.flatMap((n) => (songs[n] ? [songs[n].title] : []));
	let previous: string[] = [];
	for (const action of ['detail', 'detail', 'menu', 'selection', 'play']) {
		const app = await context.newPage();
		const state = await connect(app, {}, membership);
		await button(app, 'Browse Playlists').click();
		if (action === 'menu') {
			await button(app, 'More options for ' + playlist.name).click();
			await app.getByRole('dialog').getByRole('button', { name: 'Shuffle', exact: true }).click();
		} else if (action === 'selection') {
			await button(app, playlist.name).press('Shift+Space');
			await button(app, 'Shuffle').click();
		} else {
			await button(app, playlist.name).click();
			await button(app, action === 'play' ? 'Play playlist' : 'Shuffle playlist').click();
		}
		const rows = (await queue(app)).locator('strong');
		await expect(rows).toHaveCount(original.length);
		const order = await rows.allTextContents();
		expect([...order].sort()).toEqual([...original].sort());
		if (action === 'play') expect(order).toEqual(original);
		else if (previous.length) expect(order).not.toEqual(previous);
		expect(state.edits).toEqual([]);
		previous = order;
		await app.close();
	}
});

async function selectOfflineAvailability(page: Page) {
	await button(page, 'Collection filters').click();
	await button(page, 'Add rule').click();
	await chooseOption(page.getByLabel('Field', { exact: true }), 'availability');
	await chooseOption(page.getByLabel('Availability', { exact: true }), 'offline');
	await button(page, 'Apply').click();
}

test('shuffling the offline copy after closing the app keeps only available entries, including repeats', async ({
	page,
	context
}) => {
	await repeatShuffleDraws(context);
	await connect(page);
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await expect(button(page, 'Play playlist')).toBeVisible();
	await button(page, 'Back to playlists').click();
	await selectOfflineAvailability(page);
	await expect(button(page, playlist.name)).toBeVisible();
	await page.close();
	let previous: string[] = [];
	for (const source of ['library', 'library', 'search']) {
		const app = await context.newPage();
		const state = await connect(app);
		state.block();
		if (source === 'library') {
			await button(app, 'Browse Playlists').click();
			await button(app, playlist.name).click();
			await button(app, 'Shuffle all').click();
		} else {
			await seedOfflineMusic(app, server, 'listener', true, []);
			await button(app, 'Search').click();
			await expect(app.getByText('Searching music on this device.')).toBeVisible();
			await app.getByRole('searchbox', { name: 'Search music' }).fill(playlist.name);
			await app
				.getByRole('group', { name: 'Search category' })
				.getByRole('button', { name: 'Playlists' })
				.click();
			await button(app, 'More options for ' + playlist.name).click();
			await app.getByRole('dialog').getByRole('button', { name: 'Shuffle', exact: true }).click();
		}
		const rows = (await queue(app)).locator('strong');
		await expect(rows).toHaveCount(3);
		const order = await rows.allTextContents();
		expect([...order].sort()).toEqual(['Dawn', 'Dawn', 'Noon']);
		if (previous.length) expect(order).not.toEqual(previous);
		expect(
			state.attempts.filter((p) => p.startsWith('/playlists') || p.startsWith('/stream/'))
		).toEqual([]);
		previous = order;
		await app.close();
	}
});

test('an album puts playback beside its artwork, keeps extra actions in More and groups numbered tracks by disc', async ({
	page
}) => {
	await connect(page);
	await page.route(
		(url) => url.pathname === '/api/v3/library/albums',
		(r) =>
			r.fulfill({
				json: {
					items: [
						{ ...album, year: 2022, favorite: false, art_missing: false, cover_available: true }
					],
					total: 1,
					next: null
				}
			})
	);
	const art = await page.evaluate(() => {
		const canvas = document.createElement('canvas');
		canvas.width = canvas.height = 8;
		const ctx = canvas.getContext('2d')!;
		ctx.fillStyle = '#d87444';
		ctx.fillRect(0, 0, 8, 8);
		return canvas.toDataURL().split(',')[1];
	});
	await page.route(
		(url) => url.pathname === '/api/v3/library/albums/paper/artwork',
		(r) => r.fulfill({ contentType: 'image/png', body: Buffer.from(art, 'base64') })
	);
	await page.route(
		(url) => url.pathname === '/api/v3/library/albums/match/paper',
		(r) =>
			r.fulfill({
				json: {
					items: songs.map((t, i) => ({
						id: t.id,
						title: t.title,
						artist_name: t.artist,
						album_title: t.album,
						album_id: t.albumId,
						disc_number: i < 2 ? 1 : 2,
						track_number: (i % 2) + 1,
						genre: 'Rock',
						format: 'FLAC',
						bit_depth: 24,
						sample_rate: 96000,
						duration_seconds: 60
					})),
					total: 4,
					limit: 200,
					offset: 0
				}
			})
	);
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	const hero = page.locator('[data-part=album-detail]');
	await expect(hero.getByRole('heading', { name: album.title })).toBeVisible();
	await expect(hero.getByText('2022 · Hi-Res Lossless', { exact: true })).toBeVisible();
	await expect(page.locator('.album-genres li')).toHaveText(['Rock']);
	const settings = hero.getByRole('button', { name: 'Settings', exact: true });
	await expect(page.locator('.mast')).toBeHidden();
	await settings.click();
	await expect(page.getByRole('searchbox', { name: 'Search settings' })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(settings).toBeFocused();
	await expect
		.poll(() =>
			page
				.locator('[data-part=album-page]')
				.evaluate((el) => getComputedStyle(el).getPropertyValue('--album-tone').trim())
		)
		.toBe('rgb(216 116 68)');
	const controls = page.locator('[data-part=album-primary-actions]');
	const actions = controls.locator('button');
	await expect(actions).toHaveCount(5);
	const names = await actions.evaluateAll((nodes) =>
		nodes.map((n) => n.getAttribute('aria-label'))
	);
	expect(names).toEqual([
		'Album actions',
		'Shuffle album',
		'Play album',
		'Favorite album',
		'Download album'
	]);
	const boxes = await actions.evaluateAll((nodes) =>
		nodes.map((n) => n.getBoundingClientRect().top)
	);
	expect(Math.max(...boxes) - Math.min(...boxes)).toBeLessThan(2);
	const albumActions = button(page, 'Album actions');
	await albumActions.click();
	const menu = page.getByRole('dialog', { name: 'Album actions' });
	await expect(menu.getByRole('button', { name: 'Pin album to Home' }).locator('svg')).toBeVisible();
	for (const name of ['Play next', 'Add to queue', 'Add to playlist', 'Save offline'])
		await expect(menu.getByRole('button', { name, exact: true }).locator('svg')).toBeVisible();
	await expect(menu.getByRole('link', { name: 'Open album in web app' }).locator('svg')).toBeVisible();
	await expect(menu.getByRole('button', { name: 'Close', exact: true })).toHaveCount(1);
	await menu.locator('footer').getByRole('button', { name: 'Close', exact: true }).click();
	await expect(menu).toHaveCount(0);
	await expect(albumActions).toBeFocused();

	await albumActions.click();
	await menu.getByRole('heading', { name: 'Album actions' }).click();
	await expect(menu).toBeVisible();
	await page.touchscreen.tap(160, 25);
	await expect(menu).toHaveCount(0);
	await expect(albumActions).toBeFocused();

	const trackActions = button(page, 'More options for Dawn');
	await trackActions.click();
	const trackMenu = page.getByRole('dialog', { name: 'Dawn' });
	await expect(trackMenu.getByRole('button', { name: 'Play next' }).locator('svg')).toBeVisible();
	await expect(trackMenu.locator('footer').getByRole('button', { name: 'Close' })).toBeVisible();
	await page.touchscreen.tap(6, 25);
	await expect(trackMenu).toHaveCount(0);
	const list = page.locator('[data-album-sheet=true]');
	await expect(list.locator('[data-part=album-disc]')).toHaveCount(2);
	await expect(list.locator('[data-part=album-disc]').first()).toContainText('2:00');
	await expect(list.locator('.index')).toHaveText(['1', '2', '1', '2']);
	await expect(button(page, 'Play Dusk').locator('svg.lucide-play')).toHaveCount(0);
	await button(page, 'Track number, ascending').click();
	await expect(list.locator('strong')).toHaveText(['Night', 'Dusk', 'Noon', 'Dawn']);
	await button(page, 'Play disc 2').click();
	await expect((await queue(page)).locator('strong')).toHaveText(['Night', 'Dusk']);
});

test('the album Download action saves every disc even when the current track filter shows a subset', async ({
	page
}) => {
	await connect(page);
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	await button(page, 'Filter album tracks').click();
	await chooseOption(availability(page), 'offline');
	await expect(page.locator('[data-album-sheet=true] .row')).toHaveCount(3);
	await button(page, 'Download album').click();
	const dialog = page.getByRole('dialog');
	await expect(dialog.getByText('4 songs saved offline.', { exact: true })).toBeVisible();
	await dialog.getByRole('button', { name: 'Close', exact: true }).click();
	await expect(button(page, 'Album downloaded')).toBeDisabled();
	await expect(page.locator('[data-album-sheet=true] .row')).toHaveCount(4);
});

test('optional album ratings appear inline and update when a rating is edited', async ({
	page
}) => {
	await connect(page);
	let dawnRating = 4;
	const requests: string[][] = [];
	await page.route(server + '/api/v3/ratings/lookup', (route) => {
		const { track_ids } = route.request().postDataJSON();
		requests.push(track_ids);
		return route.fulfill({
			json: { artists: {}, albums: {}, tracks: dawnRating ? { 'file-0': dawnRating } : {} }
		});
	});
	await page.route(server + '/api/v3/ratings/track/file-0', (route) => {
		dawnRating = route.request().postDataJSON().rating;
		return route.fulfill({ json: { rating: dawnRating, item_id: 'file-0', kind: 'track' } });
	});
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	const toggle = button(page, 'Show track ratings');
	await expect(toggle).toHaveAttribute('aria-pressed', 'false');
	await expect(button(page, 'Play Dawn')).not.toHaveAccessibleDescription(/stars/);
	expect(requests).toHaveLength(0);

	await toggle.click();
	await expect(button(page, 'Play Dawn')).toHaveAccessibleDescription(/4 out of 5 stars/);
	await expect(button(page, 'Play Night')).toHaveAccessibleDescription(/Unrated/);
	expect(await page.locator('main:visible').evaluate((el) => el.scrollWidth - el.clientWidth)).toBe(0);
	expect(requests).toEqual([songs.map((track) => track.id)]);
	await button(page, 'More options for Dawn').click();
	const rate = button(page, 'Rate 4 stars');
	await expect(rate).toHaveAttribute('aria-pressed', 'true');
	await rate.click();
	await expect.poll(() => dawnRating).toBe(0);
	await page.keyboard.press('Escape');
	await expect(button(page, 'Play Dawn')).toHaveAccessibleDescription(/Unrated/);

	await page.reload();
	await localSignIn(page, server);
	await button(page, 'Library').click();
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	await expect(toggle).toHaveAttribute('aria-pressed', 'true');
	await expect(button(page, 'Play Dawn')).toHaveAccessibleDescription(/Unrated/);
	await toggle.click();
	await expect(button(page, 'Play Dawn')).not.toHaveAccessibleDescription(/Unrated/);
});

test('album details label every source, update without rereading DN and play only the selected matches', async ({
	page
}) => {
	await page.addInitScript(() => {
		const original = IDBIndex.prototype.getAll;
		const testWindow = window as Window & { inventoryReads?: number };
		testWindow.inventoryReads = 0;
		IDBIndex.prototype.getAll = function (...args) {
			if (
				this.objectStore.transaction.db.name === 'dn.mobile.offline.v1' &&
				this.objectStore.name === 'tracks' &&
				this.name === 'scope'
			)
				testWindow.inventoryReads = (testWindow.inventoryReads ?? 0) + 1;
			return original.apply(this, args);
		};
	});
	const reads = () =>
		page.evaluate(() => (window as Window & { inventoryReads?: number }).inventoryReads ?? 0);
	const { paths } = await connect(page);
	await button(page, 'Browse Albums').click();
	await expect(button(page, album.title)).toBeVisible();
	const beforeDetail = await reads();
	await button(page, album.title).click();
	const list = page.locator('[data-album-sheet=true]');
	await button(page, 'Filter album tracks').click();
	await expect(page.getByText('4 playable tracks in DN · 3 available offline')).toBeVisible();
	expect(await reads()).toBe(beforeDetail + 1);
	for (const [i, status] of [
		'Available offline',
		'Available offline',
		'Available offline',
		'Online only'
	].entries())
		await expect(button(page, 'Play ' + songs[i].title)).toHaveAccessibleDescription(status);
	await chooseOption(availability(page), 'offline');
	await expect(list.locator('strong')).toHaveText(['Dawn', 'Noon', 'Dusk']);
	await expect(button(page, 'Play Dusk')).toContainText('3');
	expect(await reads()).toBe(beforeDetail + 1);
	await seedOfflineMusic(page, server, 'listener', false, [{ track: songs[3], origin: 'cached' }]);
	await expect(page.getByText('4 playable tracks in DN · 4 available offline')).toBeVisible();
	await expect(list.locator('strong')).toHaveText(['Dawn', 'Noon', 'Dusk', 'Night']);
	await page.locator('[data-selectable]:visible').first().press('Shift+Space');
	await button(page, 'Select loaded').click();
	await expect(page.getByText('4 selected')).toBeVisible();
	await seedOfflineMusic(page, server, 'listener', false, [
		{ track: songs[2], origin: 'downloaded' }
	]);
	await expect(page.getByText('4 selected')).toBeVisible();
	await expect(list.locator('strong')).toHaveText(['Dawn', 'Noon', 'Dusk', 'Night']);
	await button(page, 'Cancel selection').click();

	await button(page, 'Play album').click();
	await expect((await queue(page)).locator('strong')).toHaveText(['Dawn', 'Noon', 'Dusk', 'Night']);
	expect(paths.filter((p) => p === '/library/albums/match/paper')).toHaveLength(1);
});

test('playlist filtering keeps duplicate occurrences, their playable positions and the complete editing order', async ({
	page
}) => {
	const state = await connect(page);
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await expect(page.getByText('4 playable tracks in DN · 3 available offline')).toBeVisible();
	await expect(page.getByText('1 entry has no playable file in DN.')).toBeVisible();
	await expect(button(page, 'Remote interlude, unavailable in your library')).toBeDisabled();
	await chooseOption(availability(page), 'offline');
	const rows = page.locator('[data-entry]');
	await expect(rows).toHaveCount(3);
	await expect(rows.last()).toHaveAttribute('data-entry', 'e4');
	await page.locator('[data-selectable]:visible').first().press('Shift+Space');
	await button(page, 'Select loaded').click();
	await expect(page.getByText('3 selected')).toBeVisible();
	await button(page, 'Cancel selection').click();
	await choosePlaylistAction(page, 'Edit playlist');
	await expect(rows).toHaveCount(5);
	const grip = button(page, 'Reorder Dawn, position 5');
	await grip.click();
	const move = page.getByRole('dialog', { name: 'Move Dawn' });
	await move.getByLabel('Track position', { exact: false }).fill('2');
	await move.getByRole('button', { name: 'Move track' }).click();
	await expect(rows.nth(1)).toHaveAttribute('data-entry', 'e4');
	expect(state.edits).toEqual([{ track_id: 'e4', new_position: 1 }]);
	await choosePlaylistAction(page, 'Done editing');
	await expect(availability(page)).toHaveAttribute('data-value', 'offline');
	await expect(rows).toHaveCount(3);
	await rows.nth(1).getByRole('button', { name: 'Play Dawn', exact: true }).click();
	const playQueue = await queue(page);
	await expect(playQueue.locator('strong')).toHaveText(['Dawn', 'Dawn', 'Noon']);
	await expect(playQueue.locator('li').nth(1).locator('[aria-current=true]')).toBeVisible();
	expect(state.paths.filter((p) => p === '/playlists/repeat')).toHaveLength(2);
});

test('a device-filtered category carries its source into album and known playlist details and can switch locally', async ({
	page
}) => {
	const state = await connect(page);
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await expect(page.getByText('4 playable tracks in DN · 3 available offline')).toBeVisible();
	await button(page, 'Back to playlists').click();
	await button(page, 'Back to Library').click();
	await button(page, 'Browse Albums').click();
	await selectOfflineAvailability(page);
	await seedOfflineMusic(page, server, 'listener', false, [
		{
			origin: 'downloaded',
			track: {
				...songs[0],
				id: 'extra',
				title: 'One take',
				album: 'Basement tape',
				albumId: 'basement'
			}
		}
	]);
	state.block();
	await button(page, 'Basement tape').click();
	await expect(
		page.getByText('1 track available on this device. Full library count unknown.')
	).toBeVisible();
	await button(page, 'Back to Albums').click();
	await button(page, album.title).click();
	await expect(availability(page)).toHaveCount(0);
	await expect(button(page, 'Play Dawn')).toBeVisible();
	await expect(button(page, 'Play Noon')).toBeVisible();
	await expect(button(page, 'Play Dusk')).toHaveAccessibleDescription('Available offline');

	await button(page, 'Back to Albums').click();
	await button(page, 'Back to Library').click();
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	await expect(availability(page)).toHaveCount(0);
	await expect(page.getByText('4 playable tracks in DN · 3 available offline')).toBeVisible();
	await expect(button(page, 'Play Dawn')).toHaveCount(2);

	await expect(button(page, 'Play Noon')).toHaveAccessibleDescription('Available offline');

	expect(state.attempts).toEqual([]);
	await button(page, 'Play all').click();
	await expect((await queue(page)).locator('strong')).toHaveText(['Dawn', 'Noon', 'Dawn']);
	expect(state.attempts.filter((p) => !p.endsWith('/lyrics') && p !== '/ratings/lookup')).toEqual(
		[]
	);
});

test('after a cold start each offline account sees its own last DN album count', async ({
	page
}) => {
	const observed = '2025-12-31T14:00:00.000Z';
	await page.clock.setFixedTime(new Date(observed));
	const state = await connect(page, { second: 2 });
	await button(page, 'Browse Albums').click();
	await expect(button(page, album.title)).toBeVisible();
	await localSignIn(page, server, 'second');
	await seedOfflineMusic(page, server, 'second', false, saved.slice(0, 1));
	await button(page, 'Library').click();
	await button(page, 'Browse Albums').click();
	await expect(button(page, album.title)).toBeVisible();

	for (const who of ['listener', 'second']) await seedOfflineMusic(page, server, who, true, []);
	await seedOfflineMusic(page, secondServer, 'listener', true, saved.slice(0, 1));
	state.block();
	await page.clock.setFixedTime(new Date('2026-01-02T14:00:00.000Z'));
	for (const [address, who, message] of [
		[server, 'listener', '3 tracks available on this device. DN last showed 4 playable tracks on'],
		[server, 'second', '1 track available on this device. DN last showed 2 playable tracks on'],
		[secondServer, 'listener', '1 track available on this device. Full library count unknown.']
	]) {
		// The web preview keeps credentials in memory. Only sign-in endpoints are available after reload.
		await page.context().setOffline(false);
		await page.reload();
		await page.getByLabel('Server address').fill(address);
		await button(page, 'Continue').click();
		await page.getByLabel('Username', { exact: true }).fill(who);
		await page.getByLabel('Password', { exact: true }).fill('fixture');
		await button(page, 'Sign in').click();
		await expect(page.getByRole('heading', { name: 'Offline music', exact: true })).toBeVisible();
		await page.context().setOffline(true);
		await button(page, 'Library').click();
		await button(page, 'Browse Albums').click();
		await button(page, album.title).click();
		await expect(page.getByText(message)).toBeVisible();
		const date = page.locator('.device-tracks time');
		if (address === server) await expect(date).toHaveAttribute('datetime', observed);
		else await expect(date).toHaveCount(0);
		if (who === 'second') {
			await seedOfflineMusic(page, server, who, true, saved);
			await expect(
				page.getByText('3 tracks available on this device. Full library count unknown.')
			).toBeVisible();
		}
	}
	expect(state.attempts.filter((path) => path.startsWith('/library/'))).toEqual([]);
});

test('held ranges work on album tracks, repeated playlist entries and songs saved to the device', async ({
	page
}) => {
	await connect(page);
	const touch = await touchRange(page);
	async function chooseRange(first: Locator, last: Locator, length: number) {
		await first.scrollIntoViewIfNeeded();
		await touch.hold(first);
		await expect(page.getByText('1 selected', { exact: true })).toBeVisible();
		await touch.move(last);
		await expect(page.getByText(length + ' selected', { exact: true })).toBeVisible();
		await touch.lift();
	}
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	const albumRows = page.locator('[data-part=track-list]:visible [data-selectable]');
	await expect(albumRows).toHaveCount(4);
	await chooseRange(albumRows.nth(0), albumRows.nth(2), 3);
	await button(page, 'Cancel selection').click();
	await button(page, 'Library').click();
	await button(page, 'Browse Playlists').click();
	await button(page, playlist.name).click();
	const rows = page.locator('[data-entry]:visible [data-selectable]');
	await expect(rows).toHaveCount(4);
	await chooseRange(rows.first(), rows.last(), 4);
	await expect(
		page.locator(
			'[data-entry=e0] button[aria-pressed=true], [data-entry=e4] button[aria-pressed=true]'
		)
	).toHaveCount(2);
	await button(page, 'Cancel selection').click();
	await seedOfflineMusic(page, server, 'listener', false, [
		{ track: songs[3], origin: 'downloaded' }
	]);
	await button(page, 'Library').click();
	await button(page, 'Offline music').click();
	const offline = page.getByRole('region', { name: 'Offline music' });
	const local = offline.locator('[data-selectable]');
	await expect(local).toHaveCount(2);
	await chooseRange(local.first(), local.last(), 2);
	await offline.getByRole('button', { name: 'Select songs', exact: true }).click();
	await expect(offline.getByRole('group', { name: 'Selected offline songs' })).toHaveCount(0);
	await touch.close();
});

test('album flames use DN listener counts and follow mobile and web appearance changes', async ({
	page
}) => {
	await connect(page);
	const ids = songs.map((_, index) => 'ab000000-0000-0000-0000-00000000000' + index);
	let mode: string | undefined;
	const writes: unknown[] = [];
	const reads: string[][] = [];
	await page.route('**/api/v3/me/appearance', (route) => {
		if (route.request().method() === 'PUT') {
			const body = route.request().postDataJSON();
			writes.push(body);
			mode = body.track_popularity_flames;
		}
		return route.fulfill({ json: { theme: 'dark', track_popularity_flames: mode } });
	});
	await page.route('**/api/v3/library/albums/match/paper?*', (route) =>
		route.fulfill({
			json: {
				items: songs.map((t, i) => ({
					id: t.id,
					title: t.title,
					album_id: album.id,
					album_title: album.title,
					artist_name: i === 3 ? 'Guest Artist' : t.artist,
					duration_seconds: 238 + i,
					disc_number: 1,
					track_number: i + 1,
					recording_mbid: ids[i].toUpperCase()
				})),
				total: songs.length
			}
		})
	);
	await page.route('**/api/v3/albums/track-popularity', (route) => {
		reads.push(route.request().postDataJSON().recording_mbids);
		return route.fulfill({
			json: {
				recordings: Object.fromEntries(
					ids.map((id, i) => [
						id,
						i === 3 ? { listens: '50000', listeners: 100 } :
							{ listens: [30000, 20000, 80][i], listeners: [100, 12000, 15][i] }
					])
				)
			}
		});
	});
	await page.route('**/api/v3/ratings/lookup', (route) =>
		route.fulfill({ json: { artists: {}, albums: {}, tracks: { [songs[0].id]: 4, [songs[1].id]: 5, [songs[2].id]: 1 } } })
	);
	await button(page, 'Browse Albums').click();
	await button(page, album.title).click();
	const list = page.locator('[data-album-sheet=true]');
	await expect(list.getByRole('button', { name: 'Play Dawn', exact: true })).toBeVisible();
	const flames = list.locator('[data-popularity]');
	await expect(flames).toHaveCount(0);
	expect(reads).toEqual([]);
	const refresh = () => page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
	mode = 'all';
	await refresh();
	await expect(flames).toHaveCount(2);
	const standout = list.locator('[data-popularity=album_standout] svg');
	const widelyPlayed = list.locator('[data-popularity=widely_played] svg');
	await expect(standout).toHaveAttribute('fill', 'none');
	await expect(widelyPlayed).toHaveAttribute('fill', 'currentColor');
	await expect(widelyPlayed).toHaveCSS('color', await standout.evaluate((icon) => getComputedStyle(icon).color));
	expect(reads).toEqual([ids]);
	await expect(list.getByRole('button', { name: 'Play Dawn' })).toHaveAccessibleDescription(
		/Album standout/
	);
	await expect(list.getByRole('button', { name: 'Play Noon' })).toHaveAccessibleDescription(
		/Widely played/
	);
	await button(page, 'Show track ratings').click();
	const rated = list.getByRole('button', { name: 'Play Dawn', exact: true });
	await expect(rated).toHaveAccessibleDescription(/4 out of 5 stars/);
	await expect(rated.locator('.rating svg')).toHaveCount(4);
	await expect(rated.locator('.rating > span:not(.sr-only)')).toHaveCount(0);
	await expect(list.getByRole('button', { name: 'Play Noon', exact: true }).locator('.rating svg')).toHaveCount(5);
	await expect(list.getByRole('button', { name: 'Play Dusk', exact: true }).locator('.rating svg')).toHaveCount(1);
	await expect(rated.getByText('Ada', { exact: true })).toHaveCount(0);
	await expect(list.getByText('Guest Artist', { exact: true })).toBeVisible();
	const unrated = list.getByRole('button', { name: 'Play Night', exact: true });
	await expect(unrated).toHaveAccessibleDescription(/Unrated/);
	await expect(unrated.locator('.rating svg')).toHaveCount(0);
	const flame = (await rated.locator('[data-popularity]').boundingBox())!;
	const position = (await rated.locator('.index').boundingBox())!;
	const title = (await rated.locator('strong').boundingBox())!;
	const duration = (await rated.getByText('3:58').boundingBox())!;
	const rating = (await rated.locator('.rating').boundingBox())!;
	const unratedTitle = (await unrated.locator('strong').boundingBox())!;
	expect(flame.x + flame.width).toBeLessThan(position.x);
	expect(position.x + position.width).toBeLessThan(title.x);
	expect(Math.abs(flame.y + flame.height / 2 - title.y - title.height / 2)).toBeLessThan(2);
	expect(title.x).toBe(unratedTitle.x);
	expect(duration.x).toBe(title.x);
	expect(duration.y).toBeGreaterThan(title.y + title.height);
	expect(rating.x).toBeGreaterThan(duration.x + duration.width);
	expect(Math.abs(duration.y + duration.height / 2 - rating.y - rating.height / 2)).toBeLessThan(2);

	mode = 'standouts';
	await refresh();
	await expect(flames).toHaveCount(1);
	expect(reads).toEqual([ids]);
	await button(page, 'Settings').click();
	await button(page, 'Account on DroppedNeedle').click();
	await chooseOption(page.getByRole('combobox', { name: 'Popular track flames' }), 'off');
	await expect.poll(() => writes).toEqual([{ track_popularity_flames: 'off' }]);
	await button(page, 'Back').click();
	await button(page, 'Back').click();
	await expect(list).toBeVisible();
	await expect(flames).toHaveCount(0);
});
