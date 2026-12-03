import { expect, test, type Page } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { chooseOption } from './fixtures/inlineChoice';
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
	plays: songs.reduce((total, song) => total + song.plays, 0),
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
		const yearPath = /^me\/year-in-review\/(\d{1,4})$/.exec(path);
		if (yearPath) {
			yearReads.push(path);
			const detail = reviews?.find((item) => item.year === Number(yearPath[1]));
			return detail ? ok(detail) : route.fulfill({ status: 404 });
		}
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
	return { plays, writes, yearReads, savedPlaylist: () => playlist };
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
	await expect(button(page, 'Compare years')).toBeVisible();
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
	await button(page, 'Create Top 100 playlist').click();
	await expect(dialog.getByRole('status')).toContainText('Your top songs of 2026');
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
	const streams = plays.length;
	await button(page, 'Compare years').click();
	await expect(dialog.getByRole('rowheader', { name: 'Song plays' })).toBeVisible();
	await chooseOption(dialog.getByRole('combobox', { name: 'First year' }), '2025');
	await expect(dialog.getByRole('row', { name: /Song plays/ }).getByRole('cell')).toHaveText([
		'1',
		'135',
		/[−-]134/
	]);
	await page.keyboard.press('Escape');
	await expect(chapter('Keep the music')).toBeVisible();
	await expect(button(page, 'Pause soundtrack')).toContainText('After the Rain');
	expect(plays).toHaveLength(streams);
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
		await openHistory(page);
		if (reviews?.length) {
			await expect(button(page, 'Compare years')).toHaveCount(0);
			await button(page, 'View 2025 recap').click();
			await expect(page.getByRole('heading', { name: '1 play', exact: true })).toBeVisible();
		} else {
			const message = reviews ? 'No listening history yet.' : 'Your Year needs DN 3.3 or later.';
			await expect(page.getByText(message, { exact: true })).toBeVisible();
			expect(yearReads).toEqual([]);
		}
		await expect(button(page, 'Compare years')).toHaveCount(0);
		expect(plays).toEqual([]);
	});
}

function archiveYear(value: number, plays: number) {
	return {
		...year,
		year: value,
		first_day: value + '-01-01',
		last_day: value + '-12-31',
		state: 'complete',
		plays,
		listened_ms: plays * 180_000,
		plays_without_length: 0,
		longest_streak: {
			days: 23,
			first_day: value + '-05-01',
			last_day: value + '-05-23'
		}
	};
}

const earlier = { ...archiveYear(2022, 850), days_played: 80 };
const previous = {
	...archiveYear(2028, 2000),
	artists: 68,
	top_songs: songs.slice(2),
	top_artists: year.top_artists.slice(1)
};
const current = { ...archiveYear(2031, 3020), state: 'in_progress', last_day: '2031-06-20' };

async function openHistory(page: Page) {
	await button(page, 'Library').click();
	await button(page, 'Your Year').click();
	await expect(page.getByRole('heading', { name: 'Recap history' })).toBeVisible();
}

for (const returned of [103, 10]) {
	test(`saving a past year's playlist when DN returns ${returned} ranked songs`, async ({
		page
	}) => {
		// DN breaks ties within each group. Sorting by track ID would change this order.
		const ranking = Array.from({ length: 103 }, (_, i) => ({
			...songs[i % songs.length],
			id: 'track-' + (103 - i),
			name: 'Recording ' + (103 - i),
			album_id: 'archive',
			plays: Math.ceil((103 - i) / 3)
		}));
		const archived = {
			...archiveYear(
				2023,
				ranking.reduce((total, song) => total + song.plays, 0)
			),
			zone: await page.evaluate(() => Intl.DateTimeFormat().resolvedOptions().timeZone),
			top_songs: ranking.slice(0, returned)
		};
		const { writes, yearReads, savedPlaylist } = await fixture(page, [year, archived]);
		await openHistory(page);
		const reading = page.waitForRequest('**/api/v3/me/year-in-review/2023?*');
		await button(page, 'View 2023 recap').click();
		expect([...new URL((await reading).url()).searchParams]).toEqual([['zone', archived.zone]]);
		const dialog = page.getByRole('dialog', { name: 'Your Year' });
		const next = button(page, 'Next slide');
		for (const heading of [
			'Longest listening streak',
			'Song plays',
			'Your top songs',
			'Your top artists',
			'Your top album',
			'Monthly listening',
			'Keep the music'
		]) {
			await next.click();
			await expect(dialog.getByRole('heading', { name: heading, exact: true })).toBeVisible();
			if (heading === 'Your top songs') {
				const entries = dialog.getByRole('listitem');
				await expect(entries).toHaveCount(5);
				await expect(entries.first()).toContainText(ranking[0].name);
			}
		}
		expect(savedPlaylist()).toBeNull();
		expect(writes).toEqual([]);
		const full = returned >= 100;
		if (!full) {
			await expect(dialog.getByText(/only returns the top 10 songs/i)).toBeVisible();
			await expect(button(page, 'Create Top 100 playlist')).toHaveCount(0);
		}
		await button(page, full ? 'Create Top 100 playlist' : 'Save 10 ranked songs').click();
		await expect(button(page, 'Playlist saved')).toBeDisabled();
		expect(yearReads).toEqual(['me/year-in-review/2023']);
		expect(savedPlaylist()?.source_ref).toBe(
			full ? 'otohari-year-top-100:2023' : 'otohari-year:2023'
		);
		expect(writes).toEqual(archived.top_songs.slice(0, 100).map((song) => song.id));
	});
}

test('Library keeps past recaps after the Home banner is dismissed and browsing never starts the soundtrack', async ({
	page
}, testInfo) => {
	await page.clock.setFixedTime(new Date('2031-06-20T12:00:00Z'));
	const { plays, writes, yearReads } = await fixture(page, [earlier, small, current, previous]);
	await button(page, 'Dismiss Your Year banner').click();
	await openHistory(page);
	const archived = page.getByRole('button', { name: /^View \d+ recap$/ });
	await expect(archived).toHaveCount(4);
	for (const [i, number] of [2031, 2028, 2025, 2022].entries())
		await expect(archived.nth(i)).toHaveAccessibleName('View ' + number + ' recap');
	expect(yearReads).toEqual([]);
	await page.screenshot({ path: testInfo.outputPath('recap-history.png') });

	await button(page, 'View 2028 recap').click();
	const selectedYear = button(page, 'Choose a recap year');
	await expect(selectedYear).toContainText('2028');
	await expect(page.getByRole('heading', { name: 'Minutes of music' })).toBeVisible();
	await expect(page.getByText('6,000', { exact: true })).toBeVisible();
	await button(page, 'Compare years').click();
	await expect(page.getByRole('combobox', { name: 'First year' })).toContainText('2028');
	await expect(page.getByRole('combobox', { name: 'Second year' })).toContainText('2022');
	await expect(page.getByRole('row', { name: /Song plays/ }).getByRole('cell')).toHaveText([
		'2,000',
		'850',
		'+1,150'
	]);
	expect(yearReads).toEqual(['me/year-in-review/2028', 'me/year-in-review/2022']);
	await page.keyboard.press('Escape');
	await expect(selectedYear).toContainText('2028');
	await expect(page.getByRole('heading', { name: 'Minutes of music' })).toBeVisible();

	await page.evaluate(() => window.dispatchEvent(new CustomEvent('dn-back', { cancelable: true })));
	await expect(button(page, 'View 2028 recap')).toBeFocused();
	await button(page, 'View 2025 recap').click();
	await expect(page.getByRole('heading', { name: '1 play', exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(page.getByRole('heading', { name: 'Recap history' })).toBeVisible();
	await expect(button(page, 'View 2025 recap')).toBeFocused();
	await page.keyboard.press('Escape');
	await button(page, 'Home').click();
	await expect(button(page, 'Browse Recently added')).toBeVisible();
	await expect(button(page, 'Dismiss Your Year banner')).toHaveCount(0);
	expect(plays).toEqual([]);
	expect(writes).toEqual([]);
});

test('a listener compares any two eligible recaps and can reverse the difference without reloading the years', async ({
	page
}, testInfo) => {
	await page.clock.setFixedTime(new Date('2031-06-20T12:00:00Z'));
	const { yearReads, plays, writes } = await fixture(page, [small, earlier, current, previous]);
	await openHistory(page);
	await button(page, 'Compare years').click();
	await expect(page.getByRole('heading', { name: 'Compare years' })).toBeVisible();
	const first = page.getByRole('combobox', { name: 'First year' });
	const second = page.getByRole('combobox', { name: 'Second year' });
	const playsRow = page.getByRole('row', { name: /Song plays/ }).getByRole('cell');
	await expect(first).toContainText('2031');
	await expect(second).toContainText('2028');
	await expect(playsRow).toHaveText(['3,020', '2,000', '+1,020']);
	await expect(page.getByText('Year so far', { exact: true })).toBeVisible();
	expect(yearReads.slice().sort()).toEqual(['me/year-in-review/2028', 'me/year-in-review/2031']);
	await page.screenshot({ path: testInfo.outputPath('compare-years.png') });
	const monthly = page
		.locator('details')
		.filter({ has: page.getByText('Plays by month', { exact: true }) });
	await expect(monthly).not.toHaveAttribute('open', '');
	await monthly.locator('summary').click();
	await expect(monthly.getByText('Not yet available', { exact: true }).first()).toBeVisible();
	await expect(
		monthly.getByRole('row', { name: /Completed months through May/ }).getByRole('cell')
	).toHaveText(['401', '401']);
	await monthly.locator('summary').click();
	await page.setViewportSize({ width: 320, height: 640 });
	await playsRow.last().scrollIntoViewIfNeeded();
	const end = await playsRow.last().boundingBox();
	expect(end!.x + end!.width).toBeLessThanOrEqual(321);
	await page.setViewportSize({ width: 390, height: 844 });

	await chooseOption(first, '2028');
	await expect(second).toContainText('2031');
	await expect(playsRow).toHaveText(['2,000', '3,020', /[−-]1,020/]);
	await chooseOption(second, '2022');
	await expect(playsRow).toHaveText(['2,000', '850', '+1,150']);
	await chooseOption(second, '2031');
	await expect(playsRow).toHaveText(['2,000', '3,020', /[−-]1,020/]);
	expect(yearReads.slice().sort()).toEqual([
		'me/year-in-review/2022',
		'me/year-in-review/2028',
		'me/year-in-review/2031'
	]);
	await page.keyboard.press('Escape');
	await expect(page.getByRole('heading', { name: 'Recap history' })).toBeVisible();
	expect(plays).toEqual([]);
	expect(writes).toEqual([]);
});

for (const [description, recent, expectedCounts] of [
	['one year is below the threshold', archiveYear(2026, 1987), ['1,987', '1', '+1,986']],
	['both years have only a play count', { ...small, year: 2031, plays: 9 }, ['9', '1', '+8']]
] as const) {
	test('the archive compares only song plays when ' + description, async ({ page }) => {
		await page.clock.setFixedTime(new Date('2031-06-20T12:00:00Z'));
		const { plays, writes } = await fixture(page, [small, recent]);
		await openHistory(page);
		await button(page, 'Compare years').click();
		await expect(page.getByRole('rowheader')).toHaveText(['Song plays']);
		await expect(page.getByRole('row', { name: /Song plays/ }).getByRole('cell')).toHaveText([
			...expectedCounts
		]);
		await expect(page.getByText('Plays by month', { exact: true })).toHaveCount(0);
		await expect(page.getByText('Top song', { exact: true })).toHaveCount(0);
		await expect(page.getByText('Top artist', { exact: true })).toHaveCount(0);
		expect(plays).toEqual([]);
		expect(writes).toEqual([]);
	});
}

test('comparison retries a failed year and ignores a late response for a different selection', async ({
	page
}) => {
	await page.clock.setFixedTime(new Date('2031-06-20T12:00:00Z'));
	const { plays } = await fixture(page, [earlier, previous, current]);
	const previousUrl = '**/api/v3/me/year-in-review/2028?*';
	const earlierUrl = '**/api/v3/me/year-in-review/2022?*';
	await page.route(
		previousUrl,
		(route) => route.fulfill({ status: 500, json: { error: { code: 'TEMPORARY' } } }),
		{ times: 1 }
	);
	await openHistory(page);
	await button(page, 'Compare years').click();
	await button(page, 'Retry').click();
	const cells = page.getByRole('row', { name: /Song plays/ }).getByRole('cell');
	await expect(cells).toHaveText(['3,020', '2,000', '+1,020']);

	let release!: () => void;
	const hold = new Promise<void>((resolve) => (release = resolve));
	let replyFinished!: () => void;
	const finished = new Promise<void>((resolve) => (replyFinished = resolve));
	await page.route(earlierUrl, async (route) => {
		await hold;
		try {
			await route.fulfill({ json: earlier });
		} finally {
			replyFinished();
		}
	});
	const second = page.getByRole('combobox', { name: 'Second year' });
	const started = page.waitForRequest(earlierUrl);
	try {
		await chooseOption(second, '2022');
		await started;
		await chooseOption(second, '2028');
		await expect(cells).toHaveText(['3,020', '2,000', '+1,020']);
	} finally {
		release();
	}
	await finished;
	await expect(second).toContainText('2028');
	await expect(cells).toHaveText(['3,020', '2,000', '+1,020']);
	expect(plays).toEqual([]);
});

test('a new recap year appears after rollover in the same session without losing the older years', async ({
	page
}) => {
	// Use browser local time for both dates so the 15-minute summary cache straddles January 1 in every test region.
	await page.clock.setFixedTime(
		await page.evaluate(() => new Date(2030, 11, 31, 23, 59, 40).getTime())
	);
	const past = archiveYear(2030, 1150);
	const reviews = [past, earlier];
	const { yearReads, plays } = await fixture(page, reviews);
	const banner = page.getByRole('region', { name: 'Your Year', exact: true });
	await expect(banner).toContainText('2030');
	await button(page, 'Dismiss Your Year banner').click();
	await button(page, 'Library').click();
	await page.clock.setFixedTime(
		await page.evaluate(() => new Date(2031, 0, 1, 0, 0, 10).getTime())
	);
	reviews.push({ ...small, year: 2031 });
	const januaryCheck = page.waitForResponse(
		(reply) => new URL(reply.url()).pathname === '/api/v3/me/year-in-review'
	);
	await button(page, 'Home').click();
	await (await januaryCheck).finished();
	await expect(banner).toHaveCount(0);

	await button(page, 'Library').click();
	await page.clock.setFixedTime(new Date('2031-06-20T12:00:00Z'));
	reviews[reviews.length - 1] = current;
	await button(page, 'Home').click();
	await expect(banner).toContainText('2031');
	await openHistory(page);
	await expect(button(page, 'View 2030 recap')).toBeVisible();
	await expect(button(page, 'View 2022 recap')).toBeVisible();
	expect(yearReads).toEqual([]);
	expect(plays).toEqual([]);
});

test('Home refreshes the banner at local midnight while the app stays open', async ({ page }) => {
	const midnight = await page.evaluate(() => new Date(2031, 0, 1).getTime());
	await page.clock.install({ time: midnight - 120_000 });
	const older = archiveYear(2030, 1150);
	const reviews = [older];
	const { plays, yearReads } = await fixture(page, reviews);
	const banner = page.getByRole('region', { name: 'Your Year', exact: true });
	await expect(banner).toContainText('2030');
	await button(page, 'Dismiss Your Year banner').click();
	await expect(banner).toHaveCount(0);

	await page.clock.pauseAt(midnight - 10_000);
	reviews.push(current);
	const refreshed = page.waitForResponse(
		(reply) => new URL(reply.url()).pathname === '/api/v3/me/year-in-review'
	);
	await page.clock.fastForward(11_000);
	await (await refreshed).finished();
	await expect(banner).toContainText('2031');
	expect(yearReads).toEqual([]);
	expect(plays).toEqual([]);
});
