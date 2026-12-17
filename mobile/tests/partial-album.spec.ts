import { expect, test } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { chooseOption } from './fixtures/inlineChoice';
import { silentWav } from './fixtures/silentWav';
import { editionSongs } from '../src/lib/catalog/editionSongs';

const group = '72fe3516-d6ed-4a83-9370-0957c61c929d';
const release = 'fe12575d-3384-484f-8eb3-dff88d23b06a';
const server = 'https://partial.example/music';
const clip = 'https://sample.example/first.wav';
const owned = { id: 'owned', title: 'Second', artist: 'Evening', album: 'Dusk', streamUrl: '' };
const songs = [
	{ disc_number: 1, position: 1, title: 'First', recording_id: 'first', length: 99800 },
	{ disc_number: 1, position: 2, title: 'Second', recording_id: 'second' },
	{ disc_number: 2, position: 1, title: 'Bonus', media_format: 'DVD-Audio' },
	{ disc_number: 3, position: 1, title: 'Live', media_format: ' DVD-Video ' },
	{ disc_number: 4, position: 1, title: 'Film', recording_id: 'video' }
];
const list = { tracks: songs, total_tracks: 3, video_discs: [{ disc_number: 4 }] };

test('edition songs prefer recording IDs, tolerate untagged files and omit duplicate and video rows', () => {
	const tracks = [...songs, songs[0], { ...songs[0], position: 5 }];
	expect(editionSongs({ ...list, tracks }, [{ ...owned, title: '  SECOND ' }])).toEqual([
		songs[0],
		songs[2]
	]);
	expect(editionSongs(list, [{ ...owned, title: 'First', recordingMbid: 'SECOND' }])).toEqual([
		songs[0],
		songs[2]
	]);
});

for (const mode of ['selected', 'legacy', 'unavailable'] as const) {
	test('Search keeps only track 2 playable on a partial album · ' + mode, async ({ page }) => {
		const streams: string[] = [];
		const requests: unknown[] = [];
		await page.route(clip, (route) =>
			route.fulfill({ contentType: 'audio/wav', body: silentWav(8) })
		);
		await page.route(server + '/api/v3/**', async (route) => {
			const req = route.request();
			const path = new URL(req.url()).pathname.split('/api/v3/')[1];
			const json = (data: unknown) => route.fulfill({ json: data });
			if (path === 'auth/providers') return json({ local: true, oidc: false });
			if (path === 'auth/login') return json({ token: 'fixture' });
			if (path === 'me') return json({ id: 'listener', role: 'user', display_name: 'Listener' });
			if (path === 'search')
				return json({
					albums: [
						{
							id: 'copy',
							title: owned.album,
							artist: owned.artist,
							musicbrainz_id: group,
							in_library: true,
							art_missing: true
						}
					],
					tracks: [],
					artists: []
				});
			if (path === 'library/albums/match/copy')
				return json({
					items: [
						{
							...owned,
							album_id: 'copy',
							album_title: owned.album,
							artist_name: owned.artist,
							disc_number: 1,
							track_number: 2,
							recording_mbid: 'SECOND',
							art_missing: true
						}
					],
					total: 1
				});
			if (path === 'albums/' + group + '/tracks' && mode === 'selected')
				return json({ ...list, selected_release_mbid: release });
			if (path === 'albums/' + group + '/editions' && mode === 'legacy')
				return json({
					items: [{ release_mbid: 'other' }, { release_mbid: release, is_owned: true }]
				});
			if (path === 'albums/' + group + '/editions/' + release + '/tracks') return json(list);
			if (path === 'discover/track-preview') return json({ preview_url: clip, title: 'First' });
			if (path === 'requests/tracks') {
				requests.push(req.postDataJSON());
				return json({ status: 'awaiting_approval' });
			}
			if (path.startsWith('stream/')) {
				streams.push(path);
				return route.fulfill({ contentType: 'audio/wav', body: silentWav(8) });
			}
			if (await emptyBoardRead(route)) return;
			return route.fulfill({ status: 404 });
		});
		await localSignIn(page, server);
		const button = (name: string) => page.getByRole('button', { name, exact: true });
		await page
			.getByRole('navigation', { name: 'Music' })
			.getByRole('button', { name: 'Search' })
			.click();
		await page.getByRole('searchbox').fill(owned.album);
		await page.getByRole('button', { name: /Dusk Evening/ }).click();
		await expect(page.locator('[data-album-sheet] .row')).toHaveCount(1);
		const missing = page.getByRole('heading', { name: 'Missing songs' });
		if (mode !== 'unavailable') {
			await expect(missing).toBeVisible();
			await expect(page.locator('.edition-track > span')).toHaveText(['First', 'Bonus']);
			await expect(button('Request song Second')).toHaveCount(0);
			await expect(button('Request song Bonus')).toHaveCount(0);
			await expect(button('Request album')).toHaveCount(0);
			await button('Filter album tracks').click();
			const availability = page.getByRole('combobox', { name: 'Track availability' });
			await chooseOption(availability, 'offline');
			await expect(missing).toBeHidden();
			await expect(button('Play album')).toBeDisabled();
			await chooseOption(availability, 'all');
			await button('Preview track · First').click();
			await expect(page.getByRole('slider', { name: 'Sample position' })).toBeEnabled();
			await button('Close Preview track').click();
			if (process.env.OH_PLAY) {
				await expect(button('Request song First')).toHaveCount(0);
			} else {
				await button('Request song First').click();
				await expect(button('Requested First')).toBeDisabled();
				await chooseOption(availability, 'offline');
				await chooseOption(availability, 'all');
				await expect(button('Requested First')).toBeDisabled();
				expect(requests).toEqual([
					{
						track_title: 'First',
						recording_mbid: 'first',
						album_title: owned.album,
						artist_name: owned.artist,
						release_group_mbid: group,
						release_mbid: release,
						duration_seconds: 100
					}
				]);
			}
		} else {
			await expect(missing).toHaveCount(0);
			await expect(page.getByRole('alert')).toHaveCount(0);
		}
		expect(streams).toEqual([]);
		await button('Play album').click();
		await expect.poll(() => streams).toEqual(['stream/local/owned']);
		await expect(page.getByRole('heading', { name: owned.title, exact: true })).toBeVisible();
	});
}
