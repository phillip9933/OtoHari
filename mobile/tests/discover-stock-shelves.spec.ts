import { expect, test } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { silentWav } from './fixtures/silentWav';

test('stock Daily Mixes play a library recording by its file ID and keep unowned albums browsable', async ({
	page
}) => {
	const server = 'https://mix.example';
	const album = {
		title: 'Lanterns',
		artist_name: 'State Lines',
		local_id: 'album-one',
		in_library: true,
		requested: false
	};
	const streamIds: string[] = [];
	await page.addInitScript((server) => {
		localStorage.setItem(
			'dn.mobile.layout.v1.' + JSON.stringify([server, 'listener', 'home']),
			JSON.stringify([{ id: 'discover-daily_mixes', preview: true }])
		);
	}, server);
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname.slice('/api/v3'.length);
		if (path === '/auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
		if (path === '/auth/login') return route.fulfill({ json: { token: 'test' } });
		if (path === '/me')
			return route.fulfill({ json: { id: 'listener', display_name: 'Listener' } });
		if (path === '/me/section-prefs')
			return route.fulfill({
				json: {
					pages: {
						home: [],
						discover: ['weekly_set', 'daily_mixes'].map((key) => ({
							key,
							title: key,
							available: true,
							enabled: true,
							turned_off: false
						}))
					}
				}
			});
		if (path === '/discover/track-preview') {
			expect(url.searchParams.get('track')).toBe('Weather');
			expect(url.searchParams.get('artist')).toBe('Weather');
			return route.fulfill({json: {preview_url: 'http://insecure.example/sample'}});
		}
		if (path === '/discover')
			return route.fulfill({
				json: {
					weekly_set_enabled: true,
					refreshing: false,
					sections: [
						{
							key: 'daily_mixes',
							content: {
								shape: 'mixes',
								mixes: [
									{
										id: 'mix-one',
										name: 'State Lines and more',
										yours: 2,
										new: 1,
										tracks: [
											{
												title: 'Horizon',
												artist_name: 'State Lines',
												album,
												local_track_id: 'first-file'
											},
											{
												title: 'Weather',
												artist_name: 'Weather',
												album: {
													...album,
													title: 'Forecast',
													local_id: null,
													musicbrainz_id: 'release-two',
													in_library: false
												}
											},
											{
												title: 'Horizon',
												artist_name: 'State Lines',
												album,
												local_track_id: 'second-file'
											}
										]
									}
								]
							}
						}
					]
				}
			});
		if (path === '/library/tracks' && url.searchParams.has('q'))
			return route.fulfill({
				json: {
					items: [
						{
							id: 'wrong-edition',
							title: 'Horizon',
							artist_name: 'State Lines',
							album_title: 'Lanterns'
						}
					],
					total: 1
				}
			});
		if (path.startsWith('/stream/local/')) {
			streamIds.push(path.split('/').pop()!);
			return route.fulfill({ contentType: 'audio/wav', body: silentWav(30) });
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ json: {} });
	});
	await localSignIn(page, server);
	const widget = page.locator('[data-feature="discover-daily_mixes"]:visible');
	await widget.getByRole('button', { name: /State Lines and more/ }).click();
	await expect(widget.getByRole('button', { name: /Weather.*View album/ })).toBeVisible();
	const weather = widget.getByRole('listitem').filter({hasText: 'Weather'});
	await weather.getByRole('button', {name: 'Preview track'}).click();
	await expect(weather.getByRole('status')).toHaveText('No sample available for this selection.');
	await expect(weather.locator('audio')).toHaveCount(0);
	await widget
		.getByRole('button', { name: /Horizon/ })
		.nth(1)
		.click();
	await expect.poll(() => streamIds).toContain('second-file');
	expect(streamIds).not.toContain('wrong-edition');
});

test('stock album shelves preserve their reasons and paginate the full release list', async ({
	page
}) => {
	const server = 'https://shelves.example';
	const keys = [
		'new_from_your_artists',
		'gaps_in_your_artists',
		'from_your_shelves',
		'anniversaries'
	];
	const album = (title: string) => ({
		title,
		artist_name: 'Bright Moon',
		musicbrainz_id: title.toLowerCase().replaceAll(' ', '-'),
		in_library: false,
		requested: false
	});
	const release = (title: string) => ({ album: album(title), reason: 'An artist you follow' });
	await page.addInitScript(
		({ server, keys }) => {
			localStorage.setItem(
				'dn.mobile.layout.v1.' + JSON.stringify([server, 'listener', 'home']),
				JSON.stringify(keys.map((key) => ({ id: 'discover-' + key, preview: true })))
			);
		},
		{ server, keys }
	);
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname.slice('/api/v3'.length);
		const ok = (json: unknown) => route.fulfill({ json });
		if (path === '/auth/providers') return ok({ local: true, oidc: false });
		if (path === '/auth/login') return ok({ token: 'test' });
		if (path === '/me') return ok({ id: 'listener', display_name: 'Listener' });
		const row = (key: string) => ({
			key,
			title: key,
			enabled: true,
			available: true,
			turned_off: false
		});
		if (path === '/me/section-prefs')
			return ok({
				pages: {
					home: [row('anniversaries')],
					discover: ['weekly_set', ...keys.slice(0, 3)].map(row)
				}
			});
		if (path === '/discover')
			return ok({
				weekly_set_enabled: true,
				refreshing: false,
				sections: [
					{
						key: keys[0],
						content: {
							shape: 'new_releases',
							new_releases: { releases: [release('Spring Out')], total: 2 }
						}
					},
					{
						key: keys[1],
						content: {
							shape: 'gaps',
							gaps: [
								{ album: album('Missing Days'), reason: 'You have six of their albums', held: [] }
							]
						}
					},
					{
						key: keys[2],
						content: {
							shape: 'own_shelves',
							own_shelves: {
								played_a_lot: [{ album: album('Last Winter'), line: '18 plays, last in July' }],
								never_played: []
							}
						}
					}
				]
			});
		if (path === '/home')
			return ok({
				sections: [
					{
						key: 'anniversaries',
						content: {
							shape: 'shelf',
							shelf: { title: 'Anniversaries', items: [{ ...album('Old Gold'), kind: 'album' }] }
						}
					}
				]
			});
		if (path === '/discover/new-releases') {
			if (url.searchParams.get('cursor') === 'after/+?')
				return ok({ items: [release('Second Light')], next_cursor: null });
			return ok({ items: [release('Spring Out')], next_cursor: 'after/+?' });
		}
		if (await emptyBoardRead(route)) return;
		return ok({});
	});
	await localSignIn(page, server);
	await expect(
		page.getByRole('button', { name: /Missing Days.*six of their albums/ })
	).toBeVisible();
	await expect(page.getByRole('button', { name: /Last Winter.*18 plays/ })).toBeVisible();
	await expect(page.getByRole('button', { name: /Old Gold/ })).toBeVisible();
	await page.getByRole('button', { name: 'Browse New from your artists' }).click();
	await page.getByRole('button', { name: 'More releases' }).click();
	await expect(
		page.getByRole('button', { name: /Second Light.*An artist you follow/ })
	).toBeVisible();
	await expect(page.getByRole('button', { name: 'More releases' })).toHaveCount(0);
});
