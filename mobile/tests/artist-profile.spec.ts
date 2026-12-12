import { expect, test } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';

test('Search distinguishes same-name artists and shows optional profile details without blocking releases', async ({ page }) => {
	const server = 'https://artist-profile.example';
	const band = '00000000-0000-4000-8000-000000000001';
	const portraitUrl = 'https://upload.wikimedia.org/wikipedia/commons/meridian-fixture.png';
	const solo = '00000000-0000-4000-8000-000000000002';
	const biography =
		'Meridian formed in Baltimore in 2010 and recorded its first album after several years of touring. The musicians came from different local bands and combined hardcore and alternative rock. The group later recorded a studio session with a string quartet.';
	const artists = [
		{ title: 'Meridian', musicbrainz_id: band, type_info: 'Group', in_library: true, disambiguation: 'Baltimore hardcore band' },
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
		if (path === '/search') return json({ artists, albums: [
			{ ...album('Owned record', 0), id: 'owned', in_library: true, artist: 'Meridian' },
			{ ...album('Catalog record', 1), artist: 'Meridian' }
		], tracks: [], artist_status: 'ok', album_status: 'ok', track_status: 'ok' });
		if (path.endsWith('/follow-status')) return json({ followed: false });
		if (path === '/artists/' + band)
			return json({ type: 'Group', country: 'US', disambiguation: artists[0].disambiguation, tags: ['hardcore punk', 'alternative rock'] });
		if (path === '/artists/' + band + '/extended') return json({ description: biography, image: portraitUrl, images: {} });
		if (path === '/artists/' + band + '/top-albums')
			return json({
				source: 'lastfm',
				asked_source: 'lastfm',
				configured: true,
				needs_account: [],
				unavailable_sources: [],
				albums: ranked.slice(0, Number(searchParams.get('count'))).map((title, i) => ({ ...album(title, i), in_library: i === 0 }))
			});
		if (path.endsWith('/releases'))
			return json({ albums: [{ id: band, title: path.includes(solo) ? 'Fjord Signals' : 'Tour Edition', in_library: !path.includes(solo) }], eps: [], singles: [] });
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
	await expect(baltimore).toHaveAccessibleDescription('Baltimore hardcore band · Group In your library');
	const albums = page.getByRole('list', { name: 'Albums results' });
	const coverBadge = '[data-part=cover] [data-part=album-library-badge]';
	const owned = albums.getByRole('button', { name: /Owned record/ });
	const catalog = albums.getByRole('button', { name: /^Catalog record/ });
	await expect(owned).toHaveAccessibleDescription('In your library');
	await expect(owned.locator(coverBadge)).toBeVisible();
	await expect(owned.locator('.item-title svg')).toHaveCount(0);
	await expect(catalog.locator(coverBadge)).toHaveCount(0);
	await expect(catalog).not.toHaveAccessibleDescription(/In your library/);
	await expect(oslo).toHaveAccessibleDescription('Oslo electronic artist · Person');

	await baltimore.click();
	const detail = page.locator('[data-part=artist-detail]');
	await expect(detail.getByRole('heading', { name: 'Meridian', exact: true })).toBeVisible();
	await expect(detail.getByText(/Baltimore hardcore band.*Band.*United States/)).toBeVisible();
	await expect(detail.getByText('hardcore punk', { exact: true })).toBeVisible();
	await expect(detail.getByText(/Meridian formed in Baltimore/)).toBeVisible();
	const biographyButton = detail.getByRole('button', { name: 'Read artist biography' });
	await expect(biographyButton.locator('.teaser')).toHaveCSS('-webkit-line-clamp', '3');
	await biographyButton.click();
	const info = page.getByRole('dialog', { name: 'Artist biography' });
	await expect(info.getByText(biography, { exact: true })).toBeVisible();
	await page.keyboard.press('Escape');
	await expect(biographyButton).toBeFocused();
	const top = detail.getByRole('region', { name: 'Top albums' });
	await expect(top.locator('[data-part=album-card] strong')).toHaveText(ranked.slice(0, 3));
	await expect(top.getByRole('button', { name: /^Night Map/ }).locator(coverBadge)).toBeVisible();
	await expect(top.getByRole('button', { name: /^Morning Light/ }).locator(coverBadge)).toHaveCount(0);
	const release = detail.getByRole('button', { name: /^Tour Edition/ });
	await expect(release.locator(coverBadge)).toBeVisible();
	await expect(release).toHaveAccessibleDescription('In your library');
	await top.getByRole('button', { name: 'See all' }).click();
	await expect(detail.getByRole('combobox', { name: 'Artist view' })).toBeFocused();
	await expect(detail.locator('[data-part=artist-chart]').getByText('Quiet Coast', { exact: true })).toBeVisible();

	const png = async (color: string) => Buffer.from(await page.evaluate((fill) => {
		const canvas = document.createElement('canvas');
		canvas.width = 32;
		canvas.height = 20;
		const context = canvas.getContext('2d')!;
		context.fillStyle = fill;
		context.fillRect(0, 0, canvas.width, canvas.height);
		return canvas.toDataURL().split(',')[1];
	}, color), 'base64');
	const linked = await png('#448866');
	const upload = await png('#a71832');
	await page.route(portraitUrl, (route) => route.fulfill({
		contentType: 'image/png',
		headers: { 'Access-Control-Allow-Origin': '*' },
		body: linked
	}));
	const portrait = detail.getByRole('button', { name: 'View artist photo' });
	await portrait.click();
	const viewer = page.getByRole('dialog', { name: 'Meridian' });
	await expect(viewer).toBeVisible();
	const pencil = viewer.getByRole('button', { name: 'Change artist photo' });
	await pencil.click();
	const editor = page.getByRole('dialog', { name: 'Change artist photo' });
	const linkedPhoto = editor.getByRole('button', { name: 'Use Wikimedia Commons photo' });
	await expect(linkedPhoto.locator('img')).toHaveAttribute('src', /^data:image\//);
	await linkedPhoto.click();
	await expect(editor).toHaveCount(0);
	const enlarged = viewer.locator('img');
	await expect(enlarged).toHaveAttribute('src', /^data:image\/(webp|png)/);
	const initial = await enlarged.getAttribute('src');
	await pencil.click();
	await editor.locator('input[type=file]').setInputFiles({ name: 'portrait.png', mimeType: 'image/png', buffer: upload });
	await expect(editor).toHaveCount(0);
	await expect(enlarged).not.toHaveAttribute('src', initial!);
	await expect.poll(() => enlarged.evaluate((image: HTMLImageElement) => [image.naturalWidth, image.naturalHeight])).toEqual([32, 20]);
	await viewer.getByRole('button', { name: 'Close artist photo' }).click();
	await expect(portrait).toBeFocused();
	await expect(portrait.locator('img')).toHaveAttribute('src', /^data:image\/(webp|png)/);
	await portrait.click();
	await pencil.click();
	await editor.getByRole('button', { name: 'Restore default photo' }).click();
	await expect(editor).toHaveCount(0);
	await expect(enlarged).toHaveCount(0);
	await viewer.getByRole('button', { name: 'Close artist photo' }).click();

	await detail.getByRole('button', { name: 'Back', exact: true }).click();
	await oslo.click();
	await expect(detail.getByText('Oslo electronic artist · Artist', { exact: true })).toBeVisible();
	await expect(detail.getByText('Fjord Signals', { exact: true })).toBeVisible();
	await expect(detail.getByText(/Baltimore/)).toHaveCount(0);
	await expect(detail.getByRole('region', { name: 'Top albums' })).toHaveCount(0);
	await expect(detail.getByRole('alert')).toHaveCount(0);
});
