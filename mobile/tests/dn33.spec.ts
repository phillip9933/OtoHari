import { expect, test, type Page, type Route } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { chooseOption } from './fixtures/inlineChoice';
import { silentWav } from './fixtures/silentWav';

const server = 'https://dn33.example/music';

async function dn(
	page: Page,
	answer: (path: string, route: Route) => Promise<unknown> | undefined
) {
	await page.route(server + '/api/v3/**', async (route) => {
		const req = route.request();
		const path = new URL(req.url()).pathname.split('/api/v3/')[1];
		if (path === 'auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
		if (path === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
		expect(req.headers().authorization).toBe('Bearer fixture');
		if (path === 'me')
			return route.fulfill({ json: { id: 'alex', display_name: 'Alex', role: 'user' } });
		const response = answer(path, route);
		if (response) return response;
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
}

for (const origin of ['Discover', 'Account settings'] as const) {
	test('a linked listener chooses a first ListenBrainz import from ' + origin, async ({ page }) => {
		let starts = 0;
		let state: null | 'pending' | 'current' = null;
		await dn(page, (path, route) => {
			if (path === 'version') return route.fulfill({ json: { version: 'v3.3.0' } });
			if (path === 'me/scrobble-preferences') return route.fulfill({ json: {} });
			if (path === 'home/integration-status')
				return route.fulfill({ json: { listenbrainz: true } });
			if (path === 'me/listening-history/import') {
				expect(route.request().method()).toBe('POST');
				starts++;
				state = 'pending';
			}
			if (path.startsWith('me/listening-history'))
				return route.fulfill({
					json: { state, plays: 12, imported_listens: state === 'current' ? 150 : 0 }
				});
			if (path === 'me/connections')
				return route.fulfill({ json: { connections: [{ service: 'listenbrainz' }] } });
		});
		await localSignIn(page, server, 'alex');
		const button = (name: string) => page.getByRole('button', { name, exact: true });
		const settings = async () => {
			await button('Settings').click();
			await button('Account on DroppedNeedle').click();
			await button('Listening').click();
			await button('Discover history').click();
		};
		if (origin === 'Discover') await button('Discover').click();
		else await settings();

		const importButton = button('Import listening history');
		await expect(importButton).toBeVisible();
		await expect(page.getByText(/ListenBrainz will email you/)).toBeVisible();
		expect(starts).toBe(0);
		await importButton.click();
		await expect(
			page.getByText(
				origin === 'Discover' ? 'Importing your ListenBrainz history…' : 'Import in progress.',
				{ exact: true }
			)
		).toBeVisible();
		expect(starts).toBe(1);
		if (origin === 'Discover') {
			await settings();
			await expect(page.getByText('Import in progress.', { exact: true })).toBeVisible();
		}
		state = 'current';
		await button('Refresh history status').click();
		await expect(page.getByText('Imported listens from ListenBrainz · 150')).toBeVisible();
		await expect(importButton).toHaveCount(0);
	});
}

test('Discover avoids the history read that can start an import on older DN', async ({ page }) => {
	let reads = 0;
	await dn(page, (path, route) => {
		if (path.startsWith('me/listening-history')) {
			reads++;
			return route.fulfill({ json: { state: 'pending' } });
		}
	});
	await localSignIn(page, server, 'alex');
	const version = page.waitForResponse((reply) => reply.url() === server + '/api/v3/version');
	await page.getByRole('button', { name: 'Discover', exact: true }).click();
	await version;
	await expect(page.getByRole('heading', { name: 'Discover', exact: true })).toBeVisible();
	await expect(page.getByRole('button', { name: 'Import listening history' })).toHaveCount(0);
	expect(reads).toBe(0);
});

for (const stale of [false, true]) {
	test(
		'an album copy picker ' + (stale ? 'recovers a removed copy' : 'plays the selected edition'),
		async ({ page }) => {
			const group = '0be59827-36ca-4dde-b368-039ff912bbe4';
			const first = {
				id: 'first-copy',
				title: 'Pacific Lines',
				artist_name: 'Night Train',
				release_group_mbid: group,
				track_count: 1,
				art_missing: true,
				edition_label: '1998 · US · CD',
				format: 'flac',
				sample_track_title: 'Original track'
			};
			const second = {
				...first,
				id: 'second-copy',
				edition_label: '2018 · Japan · Vinyl',
				format: 'alac',
				sample_track_title: 'Remastered track'
			};
			const rows = (copy: typeof first) => ({
				items: [
					{
						id: copy.id + '-track',
						title: copy.sample_track_title,
						artist_name: copy.artist_name,
						album_title: copy.title,
						album_id: copy.id,
						release_group_mbid: group,
						track_number: 1,
						disc_number: 1,
						duration_seconds: 60,
						art_missing: true
					}
				],
				total: 1
			});
			const streams: string[] = [];
			await dn(page, (path, route) => {
				const json = (data: unknown) => route.fulfill({ json: data });
				if (path === 'library/albums') return json({ items: [first], total: 1, next: null });
				if (path === 'library/albums/match/first-copy')
					return stale ? route.fulfill({ status: 404, json: {} }) : json(rows(first));
				if (path === 'library/albums/match/second-copy' || path === 'library/albums/match/' + group)
					return json(rows(second));
				if (path === 'library/albums/first-copy/copies')
					return stale
						? route.fulfill({ status: 404, json: {} })
						: json({
								items: [
									second,
									{ ...first, id: 'empty-copy', track_count: 0, edition_label: 'Empty copy' }
								]
							});
				if (path === 'library/albums/second-copy/copies')
					return json({ items: stale ? [] : [first] });
				if (path === 'library/albums/first-copy') return json(first);
				if (path === 'library/albums/second-copy') return json(second);
				if (path.startsWith('stream/local/')) {
					streams.push(path);
					return route.fulfill({ contentType: 'audio/wav', body: silentWav() });
				}
			});
			if (stale) {
				await page.addInitScript(
					({ server, copy }) => {
						localStorage.setItem(
							'dn.mobile.home-pins.v1.' + JSON.stringify([server, 'alex']),
							JSON.stringify({
								pins: [
									{
										kind: 'album',
										id: copy.release_group_mbid,
										mbid: copy.release_group_mbid,
										localId: copy.id,
										title: copy.title,
										artist: copy.artist_name
									}
								]
							})
						);
					},
					{ server, copy: first }
				);
			}
			await localSignIn(page, server, 'alex');
			const feed = stale ? page.getByRole('region', { name: 'Pinned to Home' }) : page;
			await feed
				.getByRole('button', { name: /Pacific Lines/ })
				.first()
				.click();
			const picker = page.getByRole('combobox', { name: 'Library copy', exact: true });
			await expect(picker).toBeVisible();
			await expect(picker).toContainText(stale ? 'Unavailable copy' : '1998 · US · CD');
			if (stale) {
				await expect(page.getByText(/This copy has no playable tracks/)).toBeVisible();
				await expect(page.getByRole('button', { name: 'Request album', exact: true })).toHaveCount(
					0
				);
			}
			await picker.click();
			await expect(
				page.getByRole('option', { name: /2018 · Japan · Vinyl · ALAC.*Remastered track/ })
			).toBeVisible();
			await expect(page.getByRole('option', { name: /Empty copy/ })).toHaveCount(0);
			await chooseOption(picker, 'second-copy');
			const play = page.getByRole('button', { name: 'Play album', exact: true });
			await expect(play).toBeVisible();
			await expect(page.getByText('Remastered track', { exact: true })).toBeVisible();
			await expect(page.getByText('Original track', { exact: true })).toHaveCount(0);
			await play.click();
			await expect.poll(() => streams).toEqual(['stream/local/second-copy-track']);
		}
	);
}
