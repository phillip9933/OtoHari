import { expect, test } from '@playwright/test';
import { mixNeighbours } from '../src/lib/catalog/soundMix';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { silentWav } from './fixtures/silentWav';

test('sound mixes use the similarity ranking, change anchors on a trail, and avoid repeats', async () => {
	const signal = new AbortController().signal;
	const song = (id: string, artist = 'North') => ({ id, artist });
	const seed = song('seed'),
		old = song('old');
	const neighbours = [seed, old, song('a'), song('a'), song('b', 'north'), song('c', 'South')];
	const visit = (id: string) =>
		Promise.resolve(id === 'seed' ? neighbours : [old, song('d'), song('c')]);
	const close = await mixNeighbours('close', seed, [old], visit, signal);
	expect(close.map((t) => t.id)).toEqual(['a', 'b', 'c']);
	const artists = await mixNeighbours('artists', seed, [old], visit, signal);
	expect(artists.map((t) => t.id)).toEqual(['a', 'c', 'b']);
	const anchors: string[] = [];
	const trail = await mixNeighbours(
		'trail',
		seed,
		[old],
		(id) => {
			anchors.push(id);
			return visit(id);
		},
		signal
	);
	expect(anchors).toEqual(['seed', 'c', 'd']);
	expect(trail.map((t) => t.id)).toEqual(['a', 'b', 'c', 'd']);
	const abort = new AbortController();
	await expect(
		mixNeighbours(
			'trail',
			seed,
			[],
			async () => {
				abort.abort();
				return neighbours;
			},
			abort.signal
		)
	).rejects.toThrow();
});

test('a song menu previews a mix before changing playback and handles a server without analysis', async ({
	page
}) => {
	const server = 'https://mix.example';
	const wav = silentWav(30);
	let available = true,
		reads = 0;
	const row = (id: string, title: string, artist = 'North') => ({
		id,
		title,
		artist_name: artist,
		album_id: 'record',
		album_title: 'Railway',
		track_number: 1,
		duration_seconds: 30
	});
	const seed = row('seed', 'First song');
	const neighbours = [
		row('a', 'Second song'),
		row('b', 'Third song'),
		row('c', 'Fourth song', 'South')
	];
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const json = (value: unknown) => route.fulfill({ json: value });
		switch (url.pathname.slice('/api/v3/'.length)) {
			case 'auth/providers':
				return json({ local: true, oidc: false });
			case 'auth/login':
				return json({ token: 'fixture' });
			case 'me':
				return json({ id: 'listener', role: 'user', display_name: 'Listener' });
			case 'home':
				return json({ sections: [] });
			case 'me/section-prefs':
				return json({ pages: { home: [], discover: [] } });
			case 'library/albums':
				return json({
					items: [{ id: 'record', title: 'Railway', artist_name: 'North', art_missing: true }],
					next: null
				});
			case 'library/albums/match/record':
				return json({ items: [seed], total: 1 });
			case 'library/tracks/seed/similar': {
				reads++;
				expect(url.searchParams.get('limit')).toBe('50');
				if (!available)
					return route.fulfill({
						status: 409,
						json: { error: { code: 'SOUND_ANALYSIS_OFF', message: 'Analysis disabled' } }
					});
				return json({
					tracks: neighbours.map((track) => ({
						...track,
						track_id: track.id,
						closeness: 'close',
						shared_tags: []
					}))
				});
			}
		}
		if (url.pathname.includes('/stream/local/'))
			return route.fulfill({ body: wav, contentType: 'audio/wav' });
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await page.clock.install();
	await localSignIn(page, server);
	await page
		.getByRole('button', { name: /Railway/ })
		.first()
		.click();
	const sheet = page.getByRole('dialog', { name: 'Track Radio' });
	const open = async () => {
		await page.getByRole('button', { name: 'More options for First song' }).click();
		await page.getByRole('button', { name: 'Track Radio', exact: true }).click();
	};
	await open();
	await expect(sheet.locator('li strong')).toHaveText(['Second song', 'Third song', 'Fourth song']);
	const modePicker = sheet.getByRole('button', { name: /Radio mode/ });
	await modePicker.click();
	await expect(sheet.getByRole('group', { name: 'Radio mode' }).getByRole('button')).toHaveCount(6);
	await sheet.getByRole('button', { name: 'Artist detour', exact: true }).click();
	await expect(sheet.locator('li strong')).toHaveText(['Fourth song']);
	await expect(modePicker).toBeFocused();
	await modePicker.click();
	await sheet.getByRole('button', { name: 'Near and far', exact: true }).click();
	await expect(sheet.locator('li strong')).toHaveText(['Second song', 'Fourth song', 'Third song']);
	await modePicker.click();
	await sheet.getByRole('button', { name: 'Artist rotation' }).click();
	await expect(sheet.locator('li strong')).toHaveText(['Second song', 'Fourth song', 'Third song']);
	await sheet.getByRole('button', { name: 'Start radio queue' }).click();
	await expect(sheet).toHaveCount(0);
	// A newly analysed song is appended at the low-water mark without repeating earlier tracks.
	neighbours.push(row('d', 'Fifth song'));
	const beforeRefill = reads;
	await page.clock.fastForward(5100);
	await expect.poll(() => reads).toBe(beforeRefill + 1);
	await open();
	await expect(modePicker).toContainText('Artist rotation');
	await expect(sheet.getByRole('button', { name: 'Stop adding songs' })).toBeVisible();
	await sheet.getByRole('button', { name: 'Stop adding songs' }).click();
	await sheet.getByRole('button', { name: 'Add next' }).click();
	await expect(sheet.getByRole('alert')).toHaveText('These songs are already in the queue.');
	await sheet.getByRole('button', { name: 'Close Track Radio' }).click();
	available = false;
	await open();
	await expect(sheet.getByRole('alert')).toHaveText('Sound analysis is off in DroppedNeedle.');
	await expect(sheet.getByRole('button', { name: 'Start radio queue' })).toHaveCount(0);
});
