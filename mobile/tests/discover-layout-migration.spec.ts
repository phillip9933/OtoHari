import { expect, test } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';

test('stock Discover upgrades saved placements in order and refreshes through the snapshot', async ({
	page
}) => {
	const server = 'https://discover-layout.example';
	const calls: string[] = [];
	await page.addInitScript((server) => {
		const home = [
			{ id: 'discover-new_from_followed', title: 'My new records', preview: false },
			{ id: 'library-tracks', preview: false },
			{ id: 'discover-fresh_releases', preview: false },
			{ id: 'discover-top_picks', preview: false }
		];
		localStorage.setItem(
			'dn.mobile.boards.v2.' + JSON.stringify([server, 'listener']),
			JSON.stringify({
				layouts: {
					home,
					discover: [
						{ id: 'discover-discover_queue', preview: false },
						{ id: 'discover-sound_bench', preview: true }
					]
				},
				filters: []
			})
		);
	}, server);
	await page.route(server + '/api/v3/**', async (route) => {
		const path = new URL(route.request().url()).pathname.slice('/api/v3'.length);
		const json = (data: unknown) => route.fulfill({ json: data });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'fixture' });
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener' });
		if (path === '/me/section-prefs')
			return json({
				pages: {
					home: [],
					discover: [
						{ key: 'weekly_set', enabled: true, available: true },
						{ key: 'sound_bench', enabled: true, available: true }
					]
				}
			});
		if (path.startsWith('/discover')) calls.push(route.request().method() + ' ' + path);
		if (await emptyBoardRead(route)) return;
		return json({});
	});
	await localSignIn(page, server);
	const home = page.locator('[data-board="home"]:visible [data-widget]');
	await expect
		.poll(() => home.evaluateAll((els) => els.map((el) => el.getAttribute('data-widget'))))
		.toEqual(['discover-new_from_your_artists', 'library-tracks', 'discover-weekly_set']);
	await expect(home.first()).toHaveAccessibleName('My new records');
	await expect(home.first()).toHaveClass(/shortcut/);
	await page.getByRole('button', { name: 'Discover', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Browse This week' })).toBeVisible();
	await expect(
		page.getByText('By ear becomes available when DN has analysed tracks in your library.')
	).toBeVisible();
	calls.length = 0;
	await page.getByRole('button', { name: 'Refresh recommendations' }).click();
	await expect(page.getByText('Recommendations refreshed.')).toBeVisible();
	expect(calls).toContain('GET /discover');
	expect(calls).not.toContain('POST /discover/refresh');
});
