import { expect, test } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';

test('Search distinguishes same-name artists and shows optional profile details without blocking releases', async ({ page }) => {
	const server = 'https://artist-profile.example';
	const band = '00000000-0000-4000-8000-000000000001';
	const solo = '00000000-0000-4000-8000-000000000002';
	const biography =
		'Meridian formed in Baltimore in 2010 and recorded its first album after several years of touring. The musicians came from different local bands and combined hardcore and alternative rock. The group later recorded a studio session with a string quartet.';
	const artists = [
		{ title: 'Meridian', musicbrainz_id: band, type_info: 'Group', disambiguation: 'Baltimore hardcore band' },
		{ title: 'Meridian', musicbrainz_id: solo, type_info: 'Person', disambiguation: 'Oslo electronic artist' }
	];
	const ranked = ['Night Map', 'Morning Light', 'Distance', 'Quiet Coast'];
	const album = (title: string, index: number) => ({
		title,
		musicbrainz_id: '00000000-0000-4000-8000-' + String(10 + index).padStart(12, '0'),
		artist_name: 'Meridian',
		in_library: false
	});
	await page.route(server + '/api/v3/**', async (route) => {
		const { pathname, searchParams } = new URL(route.request().url());
		const path = pathname.slice('/api/v3'.length);
		const json = (body: unknown) => route.fulfill({ json: body });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'fixture' });
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener', role: 'user' });
		if (path === '/search') return json({ artists, albums: [], tracks: [], artist_status: 'ok', album_status: 'ok', track_status: 'ok' });
		if (path.endsWith('/follow-status')) return json({ followed: false });
		if (path === '/artists/' + band)
			return json({ type: 'Group', country: 'US', disambiguation: artists[0].disambiguation, tags: ['hardcore punk', 'alternative rock'] });
		if (path === '/artists/' + band + '/extended') return json({ description: biography, images: {} });
		if (path === '/artists/' + band + '/top-albums')
			return json({
				source: 'lastfm',
				asked_source: 'lastfm',
				configured: true,
				needs_account: [],
				unavailable_sources: [],
				albums: ranked.slice(0, Number(searchParams.get('count'))).map(album)
			});
		if (path.endsWith('/releases'))
			return json({ albums: [{ id: band, title: path.includes(solo) ? 'Fjord Signals' : 'Tour Edition' }], eps: [], singles: [] });
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404 });
	});

	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Search', exact: true }).click();
	const query = page.getByRole('searchbox', { name: 'Search music' });
	await query.fill('Meridian');
	await query.press('Enter');
	const matches = page.getByRole('list', { name: 'Artists results' }).getByRole('button', { name: 'Meridian', exact: true });
	const baltimore = matches.filter({ hasText: 'Baltimore hardcore band' });
	const oslo = matches.filter({ hasText: 'Oslo electronic artist' });
	await expect(baltimore).toHaveAccessibleDescription('Baltimore hardcore band · Group');
	await expect(oslo).toHaveAccessibleDescription('Oslo electronic artist · Person');

	await baltimore.click();
	const detail = page.locator('[data-part=artist-detail]');
	await expect(detail.getByRole('heading', { name: 'Meridian', exact: true })).toBeVisible();
	await expect(detail.getByText(/Baltimore hardcore band.*Band.*United States/)).toBeVisible();
	await expect(detail.getByText('hardcore punk', { exact: true })).toBeVisible();
	await expect(detail.getByText(/Meridian formed in Baltimore/)).toBeVisible();
	await expect(detail.getByText(biography, { exact: true })).toHaveCount(0);
	await detail.getByRole('button', { name: 'Read more' }).click();
	await expect(detail.getByText(biography, { exact: true })).toBeVisible();
	await detail.getByRole('button', { name: 'Show less' }).click();
	const top = detail.getByRole('region', { name: 'Top albums' });
	await expect(top.locator('[data-part=album-card] strong')).toHaveText(ranked.slice(0, 3));
	await expect(detail.getByText('Tour Edition', { exact: true })).toBeVisible();
	await top.getByRole('button', { name: 'See all' }).click();
	await expect(detail.getByRole('combobox', { name: 'Artist view' })).toBeFocused();
	await expect(detail.locator('[data-part=artist-chart]').getByText('Quiet Coast', { exact: true })).toBeVisible();

	await detail.getByRole('button', { name: 'Back', exact: true }).click();
	await oslo.click();
	await expect(detail.getByText('Oslo electronic artist · Artist', { exact: true })).toBeVisible();
	await expect(detail.getByText('Fjord Signals', { exact: true })).toBeVisible();
	await expect(detail.getByText(/Baltimore/)).toHaveCount(0);
	await expect(detail.getByRole('region', { name: 'Top albums' })).toHaveCount(0);
	await expect(detail.getByRole('alert')).toHaveCount(0);
});
