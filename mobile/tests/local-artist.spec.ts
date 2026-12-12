import { minimizePlayer } from './fixtures/minimizePlayer';
import { chooseOption } from './fixtures/inlineChoice';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';

test('a local artist links credited songs, paginated guest appearances and the DN web artist', async ({
	page,
	context
}) => {
	const server = 'https://artist.example/music',
		artistId = 'guest artist',
		artistPath = '/library/artists/' + encodeURIComponent(artistId);
	const mbid = '64b535c0-2ab8-4051-83e7-06856fda2a45';
	const related = '11111111-1111-4111-a111-111111111111';
	const bio =
		'Guest Artist formed in 1994. ' +
		'Their live arrangements feature piano and an upright bass. '.repeat(5).trimEnd();
	const release = (id: string, title: string, artist_name: string) => ({
		id,
		title,
		artist_name,
		art_missing: true,
		favorite: false
	});
	const song = {
		id: 'guest-song',
		title: 'After Hours',
		album_id: 'compilation',
		album_title: 'Night Cohort',
		artist_name: 'Guest Artist',
		disc_number: 1,
		track_number: 1,
		art_missing: true,
		favorite: false,
		duration_seconds: 1
	};
	let favorite = false,
		useLastFm = false;
	const read: string[] = [];
	const playbackPages: string[] = [];
	await context.route(server + artistPath, (route) =>
		route.fulfill({ contentType: 'text/html', body: '<title>DN artist</title>' })
	);
	await page.route(server + '/api/v3/**', async (route) => {
		const req = route.request(),
			url = new URL(req.url()),
			path = url.pathname.slice('/music/api/v3'.length),
			json = (data: unknown) => route.fulfill({ json: data });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'fixture' });
		expect(req.headers().authorization).toBe('Bearer fixture');
		if (path === '/me') return json({ id: 'guest', role: 'user', display_name: 'Guest' });
		if (path === '/home') return json({ sections: [] });
		if (path === '/me/section-prefs') return json({ pages: {} });
		if (path === '/library/albums') return json({ items: [], total: 0 });
		if (path === '/library/artists')
			return json({
				items: [
					{
						id: artistId,
						name: 'Guest Artist',
						album_count: 1,
						track_count: 1,
						artist_mbid: mbid,
						favorite
					}
				],
				total: 1
			});
		if (path === '/artists/' + mbid)
			return json({ type: 'Group', country: 'US', tags: ['soul', 'rhythm and blues', 'soul'] });
		if (path === '/artists/' + mbid + '/extended') return json({ description: bio });
		if (path === '/artists/' + mbid + '/similar')
			return json({
				similar_artists: [
					{ name: 'Guest Artist', musicbrainz_id: mbid },
					{ name: 'Kindred Act', musicbrainz_id: related }
				]
			});
		if (path === '/artists/' + related + '/releases')
			return json({ albums: [{ id: related, title: 'Related Release' }], eps: [], singles: [] });
		if (path === '/ratings/lookup') return json({ tracks: { encore: 4 } });
		if (path === artistPath + '/albums') {
			read.push('albums');
			return json({ items: [release('solo', 'Solo sessions', 'Guest Artist')], total: 1 });
		}
		if (path === artistPath + '/appearances') {
			const after = url.searchParams.get('after');
			if (url.searchParams.get('limit') !== '6')
				read.push(after ? 'later appearances' : 'appearances');
			return json(
				after
					? { items: [release('compilation', 'Night Cohort', 'Various Artists')], total: 2 }
					: { items: [release('pair', 'Night Duo', 'Night Duo')], total: 2, next: 'second-page' }
			);
		}
		if (path === '/library/albums/match/compilation') return json({ items: [song], total: 1 });
		if (path === '/favorites/artist/' + encodeURIComponent(artistId)) {
			expect(req.postDataJSON()).toEqual({ favorited: true });
			favorite = true;
			return json({ favorited: favorite });
		}
		if (path.endsWith('/top-songs')) {
			expect(url.searchParams.get('source')).toBe('listenbrainz');
			expect(url.searchParams.get('count')).toBe('50');
			return json({
				source: useLastFm ? 'lastfm' : 'listenbrainz',
				songs: [{ recording_mbid: 'second', listen_count: 900 }]
			});
		}
		if (path === '/library/tracks' && url.searchParams.has('artist_id')) {
			expect(url.searchParams.get('artist_id')).toBe(artistId);
			const album = url.searchParams.get('album_id');
			if (album)
				return json({
					items: album === song.album_id ? [song] : [],
					total: Number(album === song.album_id)
				});
			const second = { ...song, id: 'encore', title: 'Encore', recording_mbid: 'second' };
			if (url.searchParams.get('favorites') === 'true')
				return json({ items: [{ ...song, favorite: true }], total: 1 });
			if (url.searchParams.has('rating')) {
				expect(url.searchParams.get('rating')).toBe('1');
				expect(url.searchParams.get('rating_mode')).toBe('at_least');
				return json({ items: [second], total: 1 });
			}
			read.push('songs');
			const after = url.searchParams.get('after');
			const sort = url.searchParams.get('sort');
			if (url.searchParams.get('limit') === '200') {
				expect(url.searchParams.get('order')).toBe('asc');
				playbackPages.push(sort + ':' + (after ?? 'first'));
			}
			const order = sort === 'random' ? [second, song] : [song, second];
			if (after) return json({ items: [order[1]], total: 2 });
			return json({ items: [order[0]], total: 2, next: 'next' });
		}
		if (path === '/stream/local/guest-song' || path === '/stream/local/encore')
			return route.fulfill({
				path: fileURLToPath(
					new URL('../../server/tests/fixtures/library/management_full.wav', import.meta.url)
				),
				contentType: 'audio/wav'
			});
		if (await emptyBoardRead(route)) return;
		if (path.startsWith('/artists/') || path.startsWith('/covers/artist/'))
			return route.fulfill({ status: 404, json: {} });
		throw Error('Unexpected DN endpoint ' + path);
	});
	await page.goto('/');
	await page.getByLabel('Server address').fill(server);
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByLabel('Username', { exact: true }).fill('guest');
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Artists', exact: true }).click();
	await page.setViewportSize({ width: 320, height: 700 });
	const showQueue = page.getByRole('button', { name: 'Show play queue', exact: true });
	const hideQueue = page.getByRole('button', { name: 'Hide play queue', exact: true });
	async function verifyPlayback(titles: string[]) {
		await expect(page.getByRole('heading', { name: titles[0], exact: true })).toBeVisible();
		await showQueue.click();
		await expect(page.locator('[data-part="play-queue"] strong')).toHaveText(titles);
		await hideQueue.click();
		await minimizePlayer(page);
	}
	await page.getByRole('button', { name: 'More options for Guest Artist', exact: true }).click();
	const rowMenu = page.getByRole('dialog', { name: 'Guest Artist', exact: true });
	await expect(rowMenu.getByRole('button', { name: 'Shuffle all', exact: true })).toBeVisible();
	await rowMenu.getByRole('button', { name: 'Play all', exact: true }).click();
	await verifyPlayback(['After Hours', 'Encore']);
	expect(playbackPages).toEqual(['album:first', 'album:next']);
	read.length = 0;
	await page.getByRole('button', { name: 'Switch to list view', exact: true }).click();
	await page.getByRole('button', { name: 'More options for Guest Artist', exact: true }).click();
	await expect(rowMenu.getByRole('button', { name: 'Play all', exact: true })).toBeVisible();
	await expect(rowMenu.getByRole('button', { name: 'Shuffle all', exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await page.getByRole('button', { name: 'Guest Artist', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Solo sessions Guest Artist' })).toBeVisible();
	expect(read).toEqual(['albums']);
	await page.getByRole('button', { name: 'Favorite artist', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Remove artist from favorites' })).toBeVisible();
	const artistMenu = page.getByRole('button', { name: 'More artist actions', exact: true });
	await expect(page.getByRole('button', { name: 'Pin artist page to Home' })).toHaveCount(0);
	await artistMenu.click();
	const sheet = page.getByRole('dialog', { name: 'Artist actions' });
	await expect(
		sheet.getByRole('button', { name: 'Search artist catalog', exact: true })
	).toBeVisible();
	await sheet.getByRole('button', { name: 'Pin artist page to Home', exact: true }).click();
	await expect(sheet).toHaveCount(0);
	await artistMenu.click();
	await expect(sheet.getByRole('button', { name: 'Unpin artist page from Home' })).toHaveAttribute(
		'aria-pressed',
		'true'
	);
	await expect(sheet.getByRole('button', { name: 'Pin artist radio to Home' })).toHaveAttribute(
		'aria-pressed',
		'false'
	);
	await page.keyboard.press('Escape');
	await expect(artistMenu).toBeFocused();
	const header = page.locator('[data-part=local-artist-detail] [data-detail-header]');
	await expect(header.getByRole('button', { name: 'Settings', exact: true })).toBeVisible();
	await expect(header.getByRole('button', { name: /^(Play|Shuffle) all$/ })).toHaveCount(2);
	const biography = header.getByRole('button', { name: 'Read artist biography' });
	await expect(biography).toBeVisible();
	expect((await header.locator('.portrait').boundingBox())!.x).toBeLessThan(
		(await biography.boundingBox())!.x
	);
	await biography.click();
	const info = page.getByRole('dialog', { name: 'Artist biography' });
	await expect(info).toHaveClass(/full/);
	await expect(info.getByText(bio, { exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(biography).toBeFocused();
	const appearances = page.getByRole('region', { name: 'Tracks on other releases' });
	await expect(
		appearances.getByRole('button', { name: 'Play After Hours', exact: true })
	).toBeVisible();
	await expect(appearances.getByText('Night Cohort', { exact: true })).toBeVisible();
	await expect(appearances.getByRole('button', { name: 'Play Encore', exact: true })).toHaveCount(
		0
	);
	const personal = page.getByRole('region', { name: 'Your tracks' });
	await expect(
		personal.getByRole('button', { name: 'Play After Hours', exact: true })
	).toBeVisible();
	await personal.getByRole('button', { name: 'Rated', exact: true }).click();
	await expect(personal.getByRole('button', { name: 'Play Encore', exact: true })).toBeVisible();
	await expect(personal.getByText('After Hours', { exact: true })).toHaveCount(0);
	const genres = page.getByRole('region', { name: 'Genres', exact: true });
	await expect(genres.getByRole('listitem')).toHaveText(['soul', 'rhythm and blues']);
	const relatedArtists = page.getByRole('region', { name: 'Similar artists' });
	const relatedPortrait = relatedArtists.locator('[data-part=cover]');
	await expect(relatedPortrait).toHaveCSS('width', '44px');
	await relatedArtists.getByRole('button', { name: 'Kindred Act' }).click();
	const online = page.locator('[data-part=artist-detail]');
	await expect(online.getByText('Related Release', { exact: true })).toBeVisible();
	await online.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(personal.getByRole('button', { name: 'Rated' })).toHaveAttribute(
		'aria-pressed',
		'true'
	);
	expect(
		await page.locator('main').evaluate((main) => main.scrollWidth <= main.clientWidth + 1)
	).toBe(true);
	await header.getByRole('button', { name: 'Shuffle all', exact: true }).click();
	await verifyPlayback(['Encore', 'After Hours']);
	expect(playbackPages).toEqual(['album:first', 'album:next', 'random:first', 'random:next']);
	await artistMenu.click();
	await sheet.getByRole('button', { name: 'Appears on', exact: true }).click();
	const appearanceHeading = page.getByRole('heading', { name: 'Appears on', exact: true });
	await page
		.locator('[data-selectable]:visible')
		.filter({ hasText: 'Night Duo' })
		.first()
		.press('Shift+Space');
	// The compact header can bring the next-page trigger into view automatically.
	const more = page.getByRole('button', { name: 'More appearances', exact: true });
	const later = page.getByRole('button', { name: 'Select Night Cohort' });
	if (await more.isVisible()) {
		await more.click({ timeout: 1500 }).catch(async (error: unknown) => {
			if (!(await later.isVisible())) throw error;
		});
	}
	await expect(later).toBeVisible();
	await expect(page.getByRole('button', { name: 'Select Night Duo' })).toHaveAttribute(
		'aria-pressed',
		'true'
	);
	await page.getByRole('button', { name: 'Select loaded' }).click();
	await expect(page.getByText('2 selected', { exact: true })).toBeVisible();
	const dismissed = await page.evaluate(
		() => !window.dispatchEvent(new CustomEvent('dn-back', { cancelable: true }))
	);
	expect(dismissed).toBe(true);
	await expect(page.getByRole('group', { name: 'Selection actions' })).toHaveCount(0);
	await expect(appearanceHeading).toBeVisible();
	await page.getByRole('button', { name: 'Night Cohort Various Artists' }).click();
	await expect(page.getByRole('heading', { name: 'Night Cohort', exact: true })).toBeVisible();
	await page
		.locator('[data-selectable]:visible')
		.filter({ hasText: 'After Hours' })
		.first()
		.press('Shift+Space');
	await expect(page.getByText('1 selected', { exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await page.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(appearanceHeading).toBeVisible();
	await expect(page.getByRole('button', { name: 'Night Duo Night Duo' })).toBeVisible();
	await artistMenu.click();
	await sheet.getByRole('button', { name: 'All songs', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Play all', exact: true })).toHaveCount(1);
	await expect(page.getByRole('button', { name: 'Shuffle all', exact: true })).toHaveCount(1);
	const sort = page.getByRole('combobox', { name: 'Sort songs' }),
		titles = page.locator('[data-part=track-list]:visible .row strong');
	await chooseOption(sort, 'popularity');
	await expect(titles).toHaveText(['Encore', 'After Hours']);
	useLastFm = true;
	await chooseOption(sort, '');
	await chooseOption(sort, 'popularity');
	await expect(titles).toHaveText(['After Hours', 'Encore']);
	await expect(
		page.getByText('No ListenBrainz ranks available. Showing songs by title.')
	).toBeVisible();
	await page.getByRole('button', { name: 'Play After Hours', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'After Hours', exact: true })).toBeVisible();
	await minimizePlayer(page);
	await expect(page.getByRole('heading', { name: 'All songs', exact: true })).toBeVisible();
	expect(read).toContain('later appearances');
	await artistMenu.click();
	const popup = page.waitForEvent('popup');
	await page.getByRole('link', { name: 'Open artist in web app' }).click();
	const browser = await popup;
	await expect(browser).toHaveURL(server + artistPath);
	await browser.close();
	await page.getByRole('button', { name: 'Back to artists' }).click();
	await expect(page.getByRole('heading', { name: 'Artists', exact: true })).toBeVisible();
});

test('an artist with only guest tracks can play them from the library overview', async ({
	page
}) => {
	const server = 'https://guest-tracks.example';
	const guest = {
		id: 'guest-only',
		title: 'A single guest track',
		album_id: 'compilation',
		album_title: 'After midnight compilation',
		album_artist_name: 'Various Artists',
		album_artist_id: 'various-artists',
		artist_name: 'Guest Only',
		duration_seconds: 1,
		art_missing: true
	};
	const album = {
		id: guest.album_id,
		title: guest.album_title,
		artist_name: guest.album_artist_name,
		art_missing: true
	};
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname.slice('/api/v3'.length);
		const json = (data: unknown) => route.fulfill({ json: data });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'fixture' });
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener' });
		if (path === '/library/artists')
			return json({
				items: [
					{
						id: 'guest',
						name: 'Guest Only',
						album_count: 0,
						track_count: 1,
						appearance_track_count: 1
					},
					{
						id: 'lead',
						name: 'Lead Only',
						album_count: 1,
						track_count: 1,
						appearance_track_count: 0
					}
				],
				total: 2
			});
		if (path === '/library/artists/guest/albums') return json({ items: [], total: 0 });
		if (path === '/library/artists/guest/appearances') return json({ items: [album], total: 1 });
		if (path === '/library/artists/lead/albums')
			return json({
				items: [{ ...album, title: 'Lead album', artist_name: 'Lead Only' }],
				total: 1
			});
		if (path === '/library/tracks') {
			if (url.searchParams.get('album_id') === 'compilation') {
				expect(url.searchParams.get('artist_id')).toBe('guest');
				return json({ items: [guest], total: 1 });
			}
			return json({ items: [], total: 0 });
		}
		if (path === '/stream/local/' + guest.id)
			return route.fulfill({
				path: fileURLToPath(
					new URL('../../server/tests/fixtures/library/management_full.wav', import.meta.url)
				),
				contentType: 'audio/wav'
			});
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected guest track fixture request ' + path);
	});

	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Artists', exact: true }).click();
	await page.getByRole('button', { name: 'Guest Only', exact: true }).click();
	const section = page.getByRole('region', { name: 'Tracks on other releases', exact: true });
	await expect(section.getByText(guest.album_title, { exact: true })).toBeVisible();
	await section.getByRole('button', { name: 'Play ' + guest.title, exact: true }).click();
	await expect(page.getByRole('heading', { name: guest.title, exact: true })).toBeVisible();
	await minimizePlayer(page);
	await page.getByRole('button', { name: 'Back to artists', exact: true }).click();
	await page.getByRole('button', { name: 'Lead Only', exact: true }).click();
	await expect(
		page.getByRole('button', { name: 'Lead album Lead Only', exact: true })
	).toBeVisible();
	await expect(section).toHaveCount(0);
});
