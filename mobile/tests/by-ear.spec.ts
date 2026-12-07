import { expect, test } from '@playwright/test';
import { minimizePlayer } from './fixtures/minimizePlayer';
import { silentWav } from './fixtures/silentWav';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';

test('By ear uses library sound matches, compares measured sound, and starts local radio from the tuned track', async ({
	page
}) => {
	const server = 'https://ear.example';
	const seed = { track_id: 'seed', title: 'Sand', artist_name: 'Mizu', album_id: 'dunes' };
	const match = {
		...seed,
		track_id: 'match',
		title: 'Rain',
		closeness: 'very_close',
		shared_tags: ['ambient']
	};
	await page.addInitScript((server) => {
		localStorage.setItem(
			'dn.mobile.boards.v2.' + JSON.stringify([server, 'listener']),
			JSON.stringify({
				layouts: { home: [{ id: 'discover-sound_bench', preview: true }] },
				filters: []
			})
		);
	}, server);
	let reads = 0;
	const votes: string[][] = [];
	const wav = silentWav(30);
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url()),
			resource = url.pathname.slice('/api/v3/'.length);
		const ok = (json: unknown) => route.fulfill({ json });
		switch (resource) {
			case 'auth/providers':
				return ok({ local: true, oidc: false });
			case 'auth/login':
				return ok({ token: 'test' });
			case 'me':
				return ok({ id: 'listener', display_name: 'Listener', role: 'user' });
			case 'me/section-prefs':
				return ok({
					pages: {
						home: [],
						discover: [
							{ key: 'weekly_set', enabled: true, available: true },
							{ key: 'sound_bench', enabled: true, available: true }
						]
					}
				});
			case 'discover':
				return ok({
					sections: [
						{
							key: 'sound_bench',
							content: {
								shape: 'sound_bench',
								sound_bench: { seed, model: 'fixture', analysis_version: 1 }
							}
						}
					],
					refreshing: false
				});
			case 'library/tracks/seed/similar':
				return ok({ tracks: [match], analysis_version: 1 });
			case 'library/tracks':
				return ok({ items: [{ ...seed, id: 'unread', title: 'New song' }], total: 1 });
			case 'library/tracks/unread/similar':
				return route.fulfill({
					status: 404,
					json: { error: { code: 'NOT_FOUND', message: 'Not found' } }
				});
			case 'library/tracks/seed/sound':
			case 'library/tracks/match/sound': {
				reads++;
				return ok({ measures: Array.from({ length: 200 }, (_, i) => i / 200) });
			}
			case 'discover/radio/plan': {
				const plan = route.request().postDataJSON();
				expect(plan).toMatchObject({
					seed_type: 'track',
					seed_id: 'match',
					mode: 'library',
					sound_only: true
				});
				votes.push([...plan.more_like, ...plan.not_this]);
				const id = 'station' + votes.length;
				return ok({
					tracks: [
						{
							local_file_id: id,
							track_name: 'Station ' + votes.length,
							artist_name: 'Mizu',
							artist_mbid: '',
							in_library: true,
							duration_s: 30
						},
						...(votes.length === 1
							? Array.from({ length: 6 }, (_, i) => ({
									local_file_id: 'later' + i,
									track_name: 'Later ' + i,
									artist_name: 'Mizu',
									artist_mbid: '',
									in_library: true,
									duration_s: 30
								}))
							: [])
					]
				});
			}
		}
		if (resource.startsWith('stream/local/station'))
			return route.fulfill({ contentType: 'audio/wav', body: wav });
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await localSignIn(page, server);
	const bench = page.locator('[data-widget="discover-sound_bench"]');
	await expect(bench.getByRole('button', { name: 'Tune to Rain' })).toBeVisible();
	expect(reads).toBe(0);
	await bench.getByRole('button', { name: 'Compare sound' }).click();
	await expect(bench.getByRole('img', { name: 'Sound comparison' })).toBeVisible();
	expect(reads).toBe(2);
	await bench.getByRole('button', { name: 'Start radio' }).click();
	await expect(page.getByRole('heading', { name: 'Station 1', exact: true })).toBeVisible();
	await minimizePlayer(page);
	await bench.getByRole('button', { name: 'More like this' }).click();
	await expect(bench.getByText('Updated the next tracks.')).toBeVisible();
	expect(votes[1]).toEqual(['station1']);
	await bench.getByRole('button', { name: 'Not this', exact: true }).click();
	await expect.poll(() => votes.length).toBe(3);
	expect(votes[2]).toEqual(['station1']);
	await expect(bench.getByText('Playing on this station · Station 3')).toBeVisible();
	await bench.getByRole('button', { name: 'Stop radio' }).click();
	await bench.getByRole('button', { name: 'Change track' }).click();
	await bench.getByRole('searchbox', { name: 'Search library tracks' }).fill('New');
	await bench.getByRole('button', { name: /New song/ }).click();
	await expect(bench.getByText('DN has no sound analysis for this track yet.')).toBeVisible();
	await expect(bench.getByRole('button', { name: 'Start radio' })).toHaveCount(0);
});
