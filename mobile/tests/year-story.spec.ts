import { expect, test, type Page } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { silentWav } from './fixtures/silentWav';

const server = 'https://recap.example';
const credit = ['Paper Satellites', 'Neon Choir', 'Jade Harbor', 'Ferry Club', 'Echo Bloom'];
const songs = [
	'After the Rain',
	'Freight Lights',
	'Sea Glass',
	'First Ferry',
	'Blue Hour',
	'Night Window'
].map((name, i) => ({
	name,
	plays: 30 - i * 3,
	artist_name: credit[i % credit.length],
	album_id: 'record',
	album_name: 'Side A',
	id: i === 1 ? null : 'song-' + i,
	release_group_mbid: null,
	cover_available: false,
	art_missing: true
}));
const year = {
	year: 2026,
	state: 'in_progress',
	zone: 'Asia/Tokyo',
	first_day: '2026-01-01',
	last_day: '2026-12-03',
	plays: 1987,
	artists: 93,
	listened_ms: 1_303_080_000,
	days_played: 146,
	plays_without_length: 5,
	longest_streak: { days: 23, first_day: '2026-05-01', last_day: '2026-05-23' },
	top_songs: songs,
	top_artists: credit.map((name, i) => ({
		id: 'artist-' + i,
		mbid: null,
		name,
		plays: 80 - i * 8,
		art_missing: true
	})),
	top_albums: [
		{ id: 'record', name: 'Side A', artist_name: credit[0], plays: 90, art_missing: true }
	],
	months: [34, 50, 41, 80, 196, 140, 77, 53, 81, 84, 132, 34],
	busiest_month: { month: 5, plays: 196, album: null }
};
const small = {
	...year,
	year: 2025,
	plays: 1,
	state: 'too_few_plays',
	top_songs: [],
	top_artists: [],
	top_albums: []
};
const button = (page: Page, name: string | RegExp) =>
	page.getByRole('button', { name, exact: typeof name === 'string' });

async function fixture(page: Page, reviews: (typeof year)[] | null = [year, small]) {
	await page.emulateMedia({ reducedMotion: 'reduce' });
	const plays: string[] = [],
		writes: string[] = [],
		yearReads: string[] = [];
	let playlist: {
		id: string;
		name: string;
		source_ref: string;
		track_count: number;
		is_owner: boolean;
		is_public: boolean;
		is_shared: boolean;
	} | null = null;
	const wav = silentWav(20);
	await page.route(server + '/api/v3/**', async (route) => {
		const request = route.request(),
			url = new URL(request.url()),
			path = url.pathname.slice('/api/v3/'.length);
		const ok = (json: unknown) => route.fulfill({ json });
		switch (path) {
			case 'auth/providers':
				return ok({ local: true, oidc: false });
			case 'auth/login':
				return ok({ token: 'test' });
			case 'me':
				return ok({ id: 'listener', display_name: 'Listener', role: 'user' });
			case 'version':
				return ok({ version: reviews ? 'v3.3.0' : 'v3.2.0' });
			case 'me/year-in-review':
				if (!reviews) return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
				return ok({ years: reviews.map(({ year, state, plays }) => ({ year, state, plays })) });
			case 'me/year-in-review/2025':
			case 'me/year-in-review/2026':
				yearReads.push(path);
				return ok(reviews?.find((review) => path.endsWith('/' + review.year)));
			case 'library/tracks':
				if (url.searchParams.get('album_id') === 'record')
					return ok({
						items: songs
							.filter((s) => s.id)
							.map((s) => ({
								id: s.id,
								album_id: 'record',
								artist_id: 'artist-' + credit.indexOf(s.artist_name),
								genre: s.name === 'Sea Glass' ? 'Jazz' : 'Dream pop',
								duration_seconds: 180
							}))
					});
				break;
			case 'playlists': {
				if (request.method() === 'POST') {
					const { name, source_ref } = request.postDataJSON();
					playlist = {
						id: 'recap-playlist',
						name,
						source_ref,
						track_count: 0,
						is_owner: true,
						is_public: false,
						is_shared: false
					};
					return ok(playlist);
				}
				return ok({ playlists: playlist ? [playlist] : [] });
			}
			case 'playlists/recap-playlist/tracks': {
				const rows = request.postDataJSON().tracks as { track_source_id: string }[];
				writes.push(...rows.map((r) => r.track_source_id));
				playlist!.track_count = rows.length;
				return ok({ tracks: rows });
			}
			case 'playlists/recap-playlist':
				if (request.method() === 'PUT') playlist!.name = request.postDataJSON().name;
				return ok(playlist);
		}
		if (path.startsWith('stream/local/')) {
			plays.push(path);
			return route.fulfill({ contentType: 'audio/wav', body: wav });
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await localSignIn(page, server);
	return { plays, writes, yearReads };
}

test('Your Year plays in place, swipes through ranked listening, saves to DN and shares a portrait PNG', async ({
	page
}, testInfo) => {
	const { plays, writes, yearReads } = await fixture(page);
	await expect(button(page, /Play your recap/)).toBeVisible();
	expect(yearReads).toEqual([]);
	expect(plays).toEqual([]);
	await button(page, /Play your recap/).click();
	const dialog = page.getByRole('dialog', { name: 'Your Year' });
	const chapter = (name: string) => dialog.getByRole('heading', { name, exact: true });
	await expect(chapter('Minutes of music')).toBeVisible();
	await expect(dialog.getByText('21,718', { exact: true })).toBeVisible();
	await expect(button(page, 'Pause soundtrack')).toBeVisible();
	await expect.poll(() => plays[0]).toBe('stream/local/song-0');
	await dialog.screenshot({ path: testInfo.outputPath('listening-minutes.png') });
	const next = button(page, 'Next slide');
	// Use the same horizontal swipe input as a touch screen. Navigation buttons are an alternative.
	const session = await page.context().newCDPSession(page);
	const bounds = await chapter('Minutes of music').boundingBox();
	const y = bounds!.y;
	await session.send('Input.dispatchTouchEvent', {
		type: 'touchStart',
		touchPoints: [{ x: 320, y }]
	});
	for (const x of [289, 254, 212, 169, 126, 81, 45]) {
		await session.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x, y }] });
	}
	await session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
	await session.detach();
	await expect(chapter('Longest listening streak')).toBeVisible();
	await expect(dialog.getByText('23', { exact: true })).toBeVisible();
	await next.click();
	await expect(chapter('Song plays')).toBeVisible();
	await next.click();
	await expect(chapter('Your top songs')).toBeVisible();
	await expect(dialog.getByRole('listitem')).toHaveCount(5);
	await expect(dialog.getByRole('listitem').first()).toContainText('After the Rain');
	await expect(dialog.getByRole('listitem').nth(1)).toContainText('Freight Lights');
	await dialog.screenshot({ path: testInfo.outputPath('top-songs.png') });
	await next.click();
	await expect(chapter('Your top artists')).toBeVisible();
	await expect(dialog.getByRole('listitem').first()).toContainText('135 min');
	await next.click();
	await expect(chapter('Genres in your top songs')).toBeVisible();
	await expect(dialog.getByRole('listitem').first()).toContainText('Dream pop');
	await next.click();
	await expect(chapter('Your top album')).toBeVisible();
	await next.click();
	await expect(chapter('Monthly listening')).toBeVisible();
	await expect(dialog.getByRole('listitem')).toHaveCount(12);
	await page.setViewportSize({ width: 844, height: 390 });
	await expect(chapter('Monthly listening')).toBeVisible();
	await page.setViewportSize({ width: 390, height: 844 });
	await next.click();
	await expect(chapter('Keep the music')).toBeVisible();
	await button(page, 'Create recap playlist').click();
	await expect(dialog.getByRole('status')).toContainText('Your Year 2026');
	expect(writes).toEqual(['song-0', 'song-2', 'song-3', 'song-4', 'song-5']);
	await page.evaluate(() =>
		Object.defineProperty(navigator, 'canShare', { configurable: true, value: () => false })
	);
	const download = page.waitForEvent('download');
	await button(page, 'Share recap image').click();
	const image = await download;
	expect(image.suggestedFilename()).toBe('OtoHari-2026.png');
	const png = await readFile((await image.path())!);
	expect(png.subarray(1, 4).toString()).toBe('PNG');
	expect([png.readUInt32BE(16), png.readUInt32BE(20)]).toEqual([1080, 1920]);
	await image.saveAs(testInfo.outputPath('share-poster.png'));
	await button(page, 'Choose a recap year').click();
	await button(page, '2025').click();
	await expect(chapter('1 play')).toBeVisible();
	await expect(button(page, 'Play soundtrack')).toHaveCount(0);
	expect(yearReads).toEqual(['me/year-in-review/2026', 'me/year-in-review/2025']);
	await button(page, 'Close recap').click();
	await expect(button(page, /Play your recap/)).toBeFocused();
});

test('a recap closed while loading returns to the Home banner without starting music', async ({
	page
}) => {
	const { plays } = await fixture(page);
	let resume!: () => void;
	const wait = new Promise<void>((done) => (resume = done));
	await page.route('**/api/v3/me/year-in-review/2026?*', async (route) => {
		await wait;
		await route.fallback();
	});
	const started = page.waitForRequest('**/api/v3/me/year-in-review/2026?*');
	await button(page, /Play your recap/).click();
	await started;
	await page.evaluate(() => window.dispatchEvent(new CustomEvent('dn-back', { cancelable: true })));
	resume();
	await expect(button(page, /Play your recap/)).toBeFocused();
	expect(plays).toEqual([]);
});

test('the listener can pause music and advance or pause the slides independently', async ({
	page
}) => {
	await fixture(page);
	await button(page, /Play your recap/).click();
	const dialog = page.getByRole('dialog', { name: 'Your Year' });
	await button(page, 'Pause soundtrack').click();
	await expect(button(page, 'Play soundtrack')).toBeVisible();
	await page.clock.install();
	await button(page, 'Play slides automatically').click();
	await page.clock.fastForward(10_500);
	await expect(dialog.getByRole('heading', { name: 'Longest listening streak' })).toBeVisible();
	await button(page, 'Pause slides').click();
	await page.clock.fastForward(20_000);
	await expect(dialog.getByRole('heading', { name: 'Longest listening streak' })).toBeVisible();
	await expect(button(page, 'Play soundtrack')).toBeVisible();
});

test('the Home banner opens the latest eligible year and returns after reconnecting', async ({
	page
}) => {
	const { plays, yearReads } = await fixture(page, [
		{ ...small, year: 2026 },
		{ ...year, year: 2025, state: 'complete' }
	]);
	const banner = page.getByRole('region', { name: 'Your Year', exact: true });
	await expect(banner).toContainText('2025');
	await page.context().setOffline(true);
	await expect(banner).toHaveCount(0);
	await page.context().setOffline(false);
	const play = button(page, /Play your recap/);
	await expect(play).toBeVisible();
	expect(yearReads).toEqual([]);
	expect(plays).toEqual([]);
	await play.click();
	const dialog = page.getByRole('dialog', { name: 'Your Year' });
	await expect(dialog.getByRole('heading', { name: 'Minutes of music' })).toBeVisible();
	expect(yearReads).toEqual(['me/year-in-review/2025']);
	await expect(button(page, 'Pause soundtrack')).toBeVisible();
	await button(page, 'Close recap').click();
	await expect(play).toBeFocused();
});

for (const [scenario, reviews] of [
	['a server without recap support', null],
	['an empty year index', []],
	['only years below the recap threshold', [small]]
] as const) {
	test('Home stays quiet with ' + scenario, async ({ page }) => {
		const availability = reviews
			? page.waitForResponse(
					(response) => new URL(response.url()).pathname === '/api/v3/me/year-in-review'
				)
			: null;
		const { yearReads, plays } = await fixture(page, reviews && [...reviews]);
		if (availability) await (await availability).finished();
		await expect(button(page, 'Browse Recently added')).toBeVisible();
		await expect(page.getByRole('region', { name: 'Your Year', exact: true })).toHaveCount(0);
		expect(yearReads).toEqual([]);
		expect(plays).toEqual([]);
	});
}
