import { expect, test } from '@playwright/test';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';

test('a weekly pick saved on Home appears in Later, and Dig further uses the server cursor', async ({
	page
}) => {
	const server = 'https://dn.example/music';
	const id = '00000000-0000-4000-8000-000000000001';
	const artist = '00000000-0000-4000-8000-000000000003';
	const album = {
		musicbrainz_id: id,
		title: 'June rain',
		artist_id: artist,
		artist_name: 'Falls',
		requested: false,
		in_library: false
	};
	let saved = false;
	let moreReads = 0;
	let sampleReads = 0;
	await page.addInitScript((server) => {
		for (const [board, section] of [
			['home', 'discover-weekly_set'],
			['discover', 'discover-later']
		]) {
			localStorage.setItem(
				'dn.mobile.layout.v1.' + JSON.stringify([server, 'user', board]),
				JSON.stringify([{ id: section }])
			);
		}
	}, server);
	await page.route(server + '/api/v3/**', async (route) => {
		const request = route.request(),
			url = new URL(request.url());
		const path = url.pathname.split('/api/v3/')[1];
		if (path === 'auth/providers')
			return route.fulfill({ json: { local: true, oidc: false, plex: false, jellyfin: false } });
		if (path === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
		if (path === 'me') return route.fulfill({ json: { id: 'user', display_name: 'Listener' } });
		if (path === 'me/section-prefs')
			return route.fulfill({
				json: {
					pages: { home: [], discover: [{ key: 'weekly_set', enabled: true, available: true }] }
				}
			});
		if (path === 'discover')
			return route.fulfill({ json: { sections: [], section_states: [], refreshing: false } });
		if (path === 'discover/week')
			return route.fulfill({
				json: {
					status: 'ready',
					set: {
						next_set_at: Date.UTC(2027, 0, 15, 12),
						picks: [
							{
								album,
								reason: { line: 'From your listening history' },
								state: saved ? 'later' : 'open'
							}
						]
					}
				}
			});
		if (path === 'library/albums/match/00000000-0000-4000-8000-000000000005')
			return route.fulfill({
				json: { items: [{ id: 'demo-track', title: 'Morning song' }], total: 1 }
			});
		if (path === 'stream/local/demo-track') {
			sampleReads++;
			expect(request.headers().range).toBe('bytes=0-2097151');
			return route.fulfill({
				status: 206,
				contentType: 'audio/wav',
				body: Buffer.from(
					'UklGRnQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YVAAAACAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgA==',
					'base64'
				)
			});
		}
		if (path === 'discover/picks/events') return route.fulfill({ status: 204 });
		if (path === 'discover/later/' + id) {
			if (request.method() === 'PUT') {
				expect(request.postDataJSON()).toEqual({
					title: album.title,
					artist_name: album.artist_name,
					artist_mbid: artist
				});
				saved = true;
			} else {
				expect(request.method()).toBe('DELETE');
				saved = false;
			}
			return route.fulfill({ status: 204 });
		}
		if (path === 'discover/later')
			return route.fulfill({ json: { items: saved ? [{ album }] : [], next_cursor: null } });
		if (path === 'discover/week/more') {
			const cursor = url.searchParams.get('cursor');
			expect(cursor).toBe(moreReads++ ? 'page/2+' : null);
			const title = cursor ? 'City morning' : 'Blue morning';
			return route.fulfill({
				json: {
					items: [
						{
							album: {
								...album,
								in_library: !cursor,
								title,
								musicbrainz_id: cursor
									? '00000000-0000-4000-8000-000000000006'
									: '00000000-0000-4000-8000-000000000005'
							},
							reason: { line: 'Similar listeners' }
						}
					],
					next_cursor: cursor ? null : 'page/2+'
				}
			});
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Browse This week' }).click();
	await expect(page.getByRole('paragraph').filter({ hasText: 'Next set' })).toContainText('2027');
	await page.getByLabel('Actions · June rain').click();
	await page.getByRole('button', { name: 'Save for later' }).click();
	await expect(page.getByRole('button', { name: 'Remove from Later' })).toBeVisible();
	await page.getByRole('button', { name: 'Dig further' }).click();
	await expect(page.getByText('Blue morning', { exact: true })).toBeVisible();
	await page.getByLabel('Actions · Blue morning').click();
	expect(sampleReads).toBe(0);
	await page.getByRole('button', { name: 'Preview album' }).click();
	await expect(page.getByLabel('Album sample')).toBeVisible();
	expect(sampleReads).toBe(1);
	await page.getByLabel('Actions · Blue morning').click();
	await expect(page.getByLabel('Album sample')).toHaveCount(0);
	await page.getByRole('button', { name: 'More picks' }).click();
	await expect(page.getByText('City morning', { exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Discover', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Later' }).click();
	const later = page.locator('[data-collection="expanded"]:visible');
	await expect(later.getByRole('button', { name: /June rain.*Saved for later/ })).toBeVisible();
	await later.getByLabel('Actions · June rain').click();
	await later.getByRole('button', { name: 'Remove from Later' }).click();
	await expect(later.getByText('No albums saved for later.')).toBeVisible();
});

test('Discover history undoes an individual answer and a group tuning with their correct scope', async ({
	page
}) => {
	const server = 'https://dn.example/music';
	const album = '00000000-0000-4000-8000-000000000001';
	const artist = '00000000-0000-4000-8000-000000000002';
	let feedback = [
		{
			target: 'album',
			target_mbid: album,
			kind: 'know_it',
			artist_name: 'Falls',
			release_name: 'June rain'
		}
	];
	let tunings = [artist, album].map((target) => ({
		target,
		kind: 'more_from_seed',
		name: 'Falls',
		group_anchor_mbid: artist,
		group_label: 'River music'
	}));
	await page.addInitScript((server) => {
		localStorage.setItem(
			'dn.mobile.layout.v1.' + JSON.stringify([server, 'user', 'home']),
			JSON.stringify([{ id: 'discover-told', preview: false }])
		);
	}, server);
	await page.route(server + '/api/v3/**', async (route) => {
		const req = route.request(),
			url = new URL(req.url()),
			api = url.pathname.split('/api/v3/')[1];
		if (api === 'auth/providers')
			return route.fulfill({ json: { local: true, oidc: false, plex: false, jellyfin: false } });
		if (api === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
		if (api === 'me') return route.fulfill({ json: { id: 'user', display_name: 'Listener' } });
		if (api === 'me/section-prefs')
			return route.fulfill({
				json: {
					pages: { home: [], discover: [{ key: 'weekly_set', enabled: true, available: true }] }
				}
			});
		if (api === 'discover')
			return route.fulfill({ json: { sections: [], section_states: [], refreshing: false } });
		if (api === 'discover/stated-artists') return route.fulfill({ json: { items: [], limit: 12 } });
		if (api === 'discover/feedback') return route.fulfill({ json: { items: feedback } });
		if (api === 'discover/tunings') return route.fulfill({ json: { items: tunings } });
		if (api === 'discover/feedback/album/' + album && req.method() === 'DELETE') {
			feedback = [];
			return route.fulfill({ status: 204 });
		}
		if (api === 'discover/tunings/more_from_seed/' + artist && req.method() === 'DELETE') {
			expect(url.searchParams.get('group')).toBe('true');
			tunings = [];
			return route.fulfill({ status: 204 });
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Browse What you told Discover' }).click();
	await expect(page.getByRole('button', { name: 'Undo · River music' })).toHaveCount(1);
	await page.getByRole('button', { name: 'Undo · June rain' }).click();
	await expect(page.getByText('June rain', { exact: true })).toHaveCount(0);
	await page.getByRole('button', { name: 'Undo · River music' }).click();
	await expect(page.getByText('No Discover feedback yet.')).toBeVisible();
});
