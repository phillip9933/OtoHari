import { minimizePlayer } from './fixtures/minimizePlayer';
import { chooseOption } from './fixtures/inlineChoice';
import { expect, test, type Page } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';

const server = 'https://offline.example/dn';
function wav() {
	const samples = 8000 * 12,
		audio = Buffer.alloc(44 + samples * 2);
	audio.write('RIFF');
	audio.writeUInt32LE(audio.length - 8, 4);
	audio.write('WAVEfmt ', 8);
	audio.writeUInt32LE(16, 16);
	audio.writeUInt16LE(1, 20);
	audio.writeUInt16LE(1, 22);
	audio.writeUInt32LE(8000, 24);
	audio.writeUInt32LE(16000, 28);
	audio.writeUInt16LE(2, 32);
	audio.writeUInt16LE(16, 34);
	audio.write('data', 36);
	audio.writeUInt32LE(samples * 2, 40);
	return audio;
}
async function fixture(page: Page, address = server) {
	let user = 'listener',
		streams = 0,
		disconnected = false;
	const album = { id: 'evening', title: 'Pacific Lines', artist_name: 'North', art_missing: true };
	const tracks = ['Held over', 'Platform lights'].map((title, i) => ({
		title,
		id: 't' + i,
		album_id: 'evening',
		artist_id: 'north',
		genre: 'Folk',
		year: 1971,
		favorite: i === 0,
		album_title: 'Pacific Lines',
		artist_name: 'North',
		disc_number: 1,
		track_number: i + 1,
		duration_seconds: 12,
		art_missing: true
	}));
	await page.route(address + '/api/v3/**', async (route) => {
		const req = route.request(),
			url = new URL(req.url()),
			path = url.pathname.split('/api/v3')[1];
		const json = (data: unknown) => route.fulfill({ json: data });
		if (path.startsWith('/stream/local/')) {
			streams++;
			if (disconnected) return route.abort('internetdisconnected');
			expect(req.headers().authorization).toBe('Bearer fixture-' + user);
			expect(url.searchParams.has('token')).toBe(false);
			return route.fulfill({ body: wav(), contentType: 'audio/wav' });
		}
		if (disconnected) return route.abort('internetdisconnected');
		if (path === '/auth/providers') return json({ local: true, oidc: address.startsWith('http:') });
		if (path === '/auth/login') {
			user = req.postDataJSON().username;
			return json({ token: 'fixture-' + user });
		}
		expect(req.headers().authorization).toBe('Bearer fixture-' + user);
		if (path === '/me') return json({ id: user, display_name: 'Listener', role: 'user' });
		if (path === '/library/albums') return json({ items: [album], next: null, total: 1 });
		if (path === '/ratings/lookup') return json({ tracks: { t0: 5 }, albums: {}, artists: {} });
		if (path === '/library/albums/match/evening' || path === '/library/tracks') {
			const rows =
				url.searchParams.get('favorites') === 'true' ? tracks.filter((t) => t.favorite) : tracks;
			return json({ items: rows, total: rows.length });
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: { error: { code: 'NOT_FOUND' } } });
	});
	return {
		streams: () => streams,
		disconnect: async () => {
			disconnected = true;
			await page.context().setOffline(true);
		}
	};
}
async function login(page: Page, user = 'listener') {
	await page.goto('/');
	await page.getByLabel('Server address').fill(server);
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByLabel('Username').fill(user);
	await page.getByLabel('Password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
}
async function offline(page: Page) {
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Offline music', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'Offline music', exact: true })).toBeVisible();
}
async function switchSettingsPage(page: Page, name: string) {
	await page.getByRole('button', { name: 'Back', exact: true }).click();
	await page.getByRole('button', { name, exact: true }).click();
}
async function options(page: Page, name = 'Offline mode and playback cache') {
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name, exact: true }).click();
	await expect(page.getByRole('heading', { name, exact: true })).toBeVisible();
}
async function album(page: Page) {
	await page
		.getByRole('button', { name: /Pacific Lines/ })
		.first()
		.click();
	await expect(page.getByRole('button', { name: 'Play album', exact: true })).toBeVisible();
}

test('HTTP requires consent for the current address and then supports playback and offline downloads', async ({
	page
}) => {
	await page.goto('/');
	const address = new URL('/unencrypted', page.url()).href;
	const env = await fixture(page, address);
	const requests: string[] = [];
	page.on('request', (request) => {
		if (request.url().startsWith(address + '/api/v3/')) requests.push(request.url());
	});
	const serverInput = page.getByLabel('Server address');
	const consent = page.getByRole('checkbox', { name: 'Allow unencrypted HTTP for this server' });
	const continueButton = page.getByRole('button', { name: 'Continue', exact: true });
	await serverInput.fill(address);
	await expect(page.getByText('Unencrypted HTTP connection', { exact: true })).toBeVisible();
	await expect(consent).toHaveAccessibleDescription(/read or alter your password/);
	await expect(continueButton).toBeDisabled();
	await consent.check();
	await serverInput.fill(address + '/changed');
	await expect(consent).not.toBeChecked();
	await serverInput.fill(address);
	await expect(continueButton).toBeDisabled();
	expect(requests).toHaveLength(0);
	await consent.check();
	await continueButton.click();
	await expect(page.getByText('Browser sign-in requires HTTPS.', { exact: true })).toBeVisible();
	await expect(page.getByText('Unencrypted HTTP connection', { exact: true })).toBeVisible();
	await expect(page.getByRole('button', { name: 'Use browser sign-in' })).toHaveCount(0);
	await page.getByLabel('DroppedNeedle username', { exact: true }).fill('listener');
	await page.getByLabel('DroppedNeedle password', { exact: true }).fill('fixture');
	await page.getByRole('button', { name: 'Sign in', exact: true }).click();
	await album(page);
	await page.getByRole('button', { name: 'Album actions', exact: true }).click();
	await page.getByRole('dialog').getByRole('button', { name: 'Save offline', exact: true }).click();
	await expect(page.getByText('2 songs saved offline.', { exact: true })).toBeAttached();
	expect(env.streams()).toBe(2);
	await page.keyboard.press('Escape');
	await expect(page.getByRole('dialog', { name: 'Album actions' })).toBeHidden();
	await offline(page);
	await env.disconnect();
	await page
		.getByRole('region', { name: 'Offline music' })
		.getByRole('button', { name: 'Play all' })
		.click();
	const playing = page.getByRole('region', { name: 'Now playing' });
	await expect(playing.getByRole('button', { name: 'Pause', exact: true })).toBeVisible();
	await expect
		.poll(() => playing.getByRole('slider', { name: 'Playback position' }).inputValue())
		.not.toBe('0');
	expect(env.streams()).toBe(2);
});

test('saved music survives a new app session, stays private to a listener and plays with networking disconnected', async ({
	page
}) => {
	const env = await fixture(page);
	await login(page);
	await album(page);
	await page.getByRole('button', { name: 'Album actions', exact: true }).click();
	await page.getByRole('dialog').getByRole('button', { name: 'Save offline', exact: true }).click();
	await expect(page.getByText('2 songs saved offline.', { exact: true })).toBeAttached();
	expect(env.streams()).toBe(2);
	await login(page, 'other-listener');
	await offline(page);
	await expect(page.getByText(/Choose Save offline/)).toBeVisible();
	await login(page);
	await offline(page);
	await env.disconnect();
	const offlineView = page.getByRole('region', { name: 'Offline music' });
	await offlineView.getByRole('button', { name: 'Play all', exact: true }).click();
	const playing = page.getByRole('region', { name: 'Now playing' });
	await expect(playing.getByRole('button', { name: 'Pause', exact: true })).toBeVisible();
	await expect
		.poll(() => playing.getByRole('slider', { name: 'Playback position' }).inputValue())
		.not.toBe('0');
	expect(env.streams()).toBe(2);
	await minimizePlayer(page);
	await offlineView.getByRole('button', { name: 'Select songs' }).click();
	await offlineView.getByRole('button', { name: 'Select all' }).click();
	await offlineView.getByRole('button', { name: 'Remove selected' }).click();
	await offlineView.getByRole('button', { name: 'Keep music', exact: true }).click();
	await expect(offlineView.getByText('2 selected')).toBeVisible();
	await offlineView.getByRole('button', { name: 'Remove selected' }).click();
	await offlineView.getByRole('button', { name: 'Confirm removal' }).click();
	await expect(offlineView.getByText(/Choose Save offline/)).toBeVisible();
});

test('completed playback can be cached, pinned and cleared independently of saved downloads', async ({
	page
}) => {
	const env = await fixture(page);
	await login(page);
	await options(page);
	await page.getByLabel('Cache songs during playback').check();
	await expect(page.getByLabel('Cache songs during playback')).toBeChecked();
	await chooseOption(page.getByLabel('Playback cache limit'), '128');
	await page.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'Settings', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	await album(page);
	await page.getByRole('button', { name: 'Play album', exact: true }).click();
	const playing = page.getByRole('region', { name: 'Now playing' });
	await playing.getByRole('button', { name: 'Pause', exact: true }).click();
	await minimizePlayer(page);
	await offline(page);
	await page.getByRole('button', { name: 'Playback cache', exact: true }).click();
	await page.getByRole('button', { name: 'Keep Held over offline', exact: true }).click();
	await page.getByRole('button', { name: 'Saved downloads', exact: true }).click();
	await expect(
		page.getByRole('region', { name: 'Offline music' }).getByText('Held over', { exact: true })
	).toBeVisible();
	expect(env.streams()).toBe(1);
	await page
		.getByRole('navigation', { name: 'Music' })
		.getByRole('button', { name: 'Home', exact: true })
		.click();
	await album(page);
	await page.getByRole('button', { name: 'Play Platform lights', exact: true }).click();
	await playing.getByRole('button', { name: 'Pause', exact: true }).click();
	await minimizePlayer(page);
	await options(page, 'Device storage');
	await page.getByRole('button', { name: 'Clear playback cache', exact: true }).click();
	await page.getByRole('button', { name: 'Confirm clear cache', exact: true }).click();
	await expect(page.getByText('Playback cache cleared.', { exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Open offline music', exact: true }).click();
	await expect(
		page.getByRole('region', { name: 'Offline music' }).getByText('Held over', { exact: true })
	).toBeVisible();
	await page.getByRole('button', { name: 'Playback cache', exact: true }).click();
	await expect(page.getByText(/Enable caching in Offline mode and playback cache/)).toBeVisible();
	expect(env.streams()).toBe(2);
});

for (const retained of ['cached', 'automatic'] as const) {
	test(
		'Now Playing keeps a ' + retained + ' copy without a second transfer and confirms removal',
		async ({ page }) => {
			const env = await fixture(page);
			const button = (name: string) => page.getByRole('button', { name, exact: true });
			await login(page);
			await options(
				page,
				retained === 'cached' ? 'Offline mode and playback cache' : 'Download preferences'
			);
			if (retained === 'cached') {
				await page.getByLabel('Cache songs during playback').check();
			} else {
				await chooseOption(page.getByLabel('Download source'), 'favorites');
				await expect(page.getByText('1 automatic download added.', { exact: true })).toBeVisible();
			}
			await button('Back').click();
			await button('Back').click();
			await album(page);
			await button('Play album').click();
			await button('Pause').click();
			expect(env.streams()).toBe(1);
			await env.disconnect();
			await button('More actions').click();
			await page.getByText('Library actions', { exact: true }).click();
			await button(retained === 'cached' ? 'Keep cached track' : 'Keep automatic download').click();
			await expect(button('Manage track download')).toHaveText('Downloaded');
			await button('Manage track download').click();
			await button('Keep download').click();
			await expect(page.getByRole('dialog', { name: 'Remove download?' })).toHaveCount(0);
			await button('Manage track download').click();
			await button('Remove download').click();
			await expect(button('Connect to download')).toBeDisabled();
			expect(env.streams()).toBe(1);
		}
	);
}

test('opted-in downloads follow their source, keep manual upgrades and respect removals', async ({
	page
}) => {
	const env = await fixture(page);
	await login(page);
	await options(page, 'Download preferences');
	expect(env.streams()).toBe(0);
	const source = page.getByLabel('Download source');
	await expect(source).toHaveAttribute('data-value', 'off');
	await chooseOption(source, 'favorites');
	await expect(page.getByText('1 automatic download added.', { exact: true })).toBeVisible();
	expect(env.streams()).toBe(1);
	const open = page.getByRole('button', { name: 'Open offline music', exact: true });
	await switchSettingsPage(page, 'Device storage');
	await open.click();
	const shelf = page.getByRole('region', { name: 'Offline music' });
	await shelf.getByRole('button', { name: 'Automatic downloads', exact: true }).click();
	await expect(shelf.getByText('Held over', { exact: true })).toBeVisible();
	await expect(shelf.getByText('Platform lights', { exact: true })).toHaveCount(0);
	await shelf.getByRole('button', { name: 'Keep Held over offline', exact: true }).click();
	await shelf.getByRole('button', { name: 'Saved downloads', exact: true }).click();
	await expect(shelf.getByText('Held over', { exact: true })).toBeVisible();
	expect(env.streams()).toBe(1);
	await options(page, 'Download preferences');
	await chooseOption(source, 'recent');
	await expect(page.getByText('1 automatic download added.', { exact: true })).toBeVisible();
	expect(env.streams()).toBe(2);
	await switchSettingsPage(page, 'Device storage');
	await open.click();
	await shelf.getByRole('button', { name: 'Automatic downloads', exact: true }).click();
	await expect(shelf.getByText('Platform lights', { exact: true })).toBeVisible();
	await shelf
		.getByRole('button', { name: 'Remove offline copy of Platform lights', exact: true })
		.click();
	await shelf.getByRole('button', { name: 'Confirm removal', exact: true }).click();
	await options(page, 'Download preferences');
	await page.getByRole('button', { name: 'Update automatic downloads', exact: true }).click();
	await expect(page.getByText('No automatic downloads added.', { exact: true })).toBeVisible();
	expect(env.streams()).toBe(2);
	await chooseOption(source, 'off');
	await expect(source).toHaveAttribute('data-value', 'off');
	await switchSettingsPage(page, 'Device storage');
	await open.click();
	await shelf.getByRole('button', { name: 'Saved downloads', exact: true }).click();
	await expect(shelf.getByText('Held over', { exact: true })).toBeVisible();
	const saved = await page.evaluate(async () => {
		const db = await new Promise<IDBDatabase>((resolve, reject) => {
			const req = indexedDB.open('dn.mobile.offline.v1');
			req.onsuccess = () => resolve(req.result);
			req.onerror = () => reject(req.error);
		});
		return new Promise<Record<string, unknown>>((resolve, reject) => {
			const read = db.transaction('tracks').objectStore('tracks').getAll();
			read.onsuccess = () => {
				resolve(read.result[0].track);
				db.close();
			};
			read.onerror = () => reject(read.error);
		});
	});
	expect(saved).toMatchObject({
		artistId: 'north',
		albumId: 'evening',
		genre: 'Folk',
		year: 1971,
		rating: 5
	});
	await env.disconnect();
	await shelf.getByRole('button', { name: 'Play all', exact: true }).click();
	await expect(
		page
			.getByRole('region', { name: 'Now playing' })
			.getByRole('button', { name: 'Pause', exact: true })
	).toBeVisible();
	expect(env.streams()).toBe(2);
});

test('older pinned and cached entries keep their provenance and incomplete bytes stay hidden', async ({
	page
}) => {
	await fixture(page);
	await login(page);
	await page.evaluate(
		async ({ server }) => {
			const key = JSON.stringify([server, 'listener']);
			const db = await new Promise<IDBDatabase>((resolve, reject) => {
				const req = indexedDB.open('dn.mobile.offline.v1', 1);
				req.onsuccess = () => resolve(req.result);
				req.onerror = () => reject(req.error);
			});
			await new Promise<void>((resolve, reject) => {
				const tx = db.transaction(['tracks', 'options'], 'readwrite'),
					tracks = tx.objectStore('tracks');
				tx.objectStore('options').put(
					{ autoCache: true, unmeteredOnly: true, cacheMiB: 128, offlineOnly: false },
					key
				);
				for (const [id, pinned, bytes] of [
					['old saved', true, 3],
					['old cached', false, 3],
					['broken', true, 6]
				] as const)
					tracks.put({
						scope: key,
						id,
						pinned,
						bytes,
						audio: new Blob(['abc'], { type: 'audio/mpeg' }),
						used: 1,
						track: {
							id,
							title: id,
							artist: 'North',
							album: 'Old',
							streamUrl: '/api/v3/stream/local/' + encodeURIComponent(id)
						}
					});
				tx.oncomplete = () => resolve();
				tx.onerror = () => reject(tx.error);
			});
			db.close();
		},
		{ server }
	);
	await offline(page);
	const shelf = page.getByRole('region', { name: 'Offline music' });
	await expect(shelf.getByText('old saved', { exact: true })).toBeVisible();
	await expect(shelf.getByText('broken', { exact: true })).toHaveCount(0);
	await shelf.getByRole('button', { name: 'Automatic downloads', exact: true }).click();
	await expect(shelf.getByText('old cached', { exact: true })).toHaveCount(0);
	await shelf.getByRole('button', { name: 'Playback cache', exact: true }).click();
	await expect(shelf.getByText('old cached', { exact: true })).toBeVisible();
	await options(page, 'Download preferences');
	await expect(page.getByLabel('Download source')).toHaveAttribute('data-value', 'off');
	await switchSettingsPage(page, 'Device storage');
	await page.getByRole('button', { name: 'Clear playback cache', exact: true }).click();
	await page.getByRole('button', { name: 'Confirm clear cache', exact: true }).click();
	await page.getByRole('button', { name: 'Open offline music', exact: true }).click();
	await shelf.getByRole('button', { name: 'Saved downloads', exact: true }).click();
	await expect(shelf.getByText('old saved', { exact: true })).toBeVisible();
});

test('saved audio keeps viewed timed lyrics usable after restarting in airplane mode', async ({
	page
}) => {
	const env = await fixture(page);
	let reads = 0;
	await page.route(server + '/api/v3/library/tracks/t0/lyrics', async (route) => {
		reads++;
		await route.fulfill({
			json: {
				text: 'The lights come on\nWe pass the harbour',
				is_synced: true,
				lines: [
					{ start_seconds: 0, text: 'The lights come on' },
					{ start_seconds: 6, text: 'We pass the harbour' }
				]
			}
		});
	});
	const b = (name: string) => page.getByRole('button', { name, exact: true });
	const lyrics = page.locator('[data-part=lyrics]');
	await login(page);
	await album(page);
	await b('Album actions').click();
	await page.getByRole('dialog').getByRole('button', { name: 'Save offline', exact: true }).click();
	await expect(page.getByText('2 songs saved offline.', { exact: true })).toBeAttached();
	await page.getByRole('dialog').getByRole('button', { name: 'Close', exact: true }).click();
	await b('Play album').click();
	await b('Pause').click();
	await b('Lyrics').click();
	await expect(b('Seek to lyric We pass the harbour')).toBeVisible();
	expect(reads).toBe(1);
	await login(page);
	await offline(page);
	await env.disconnect();
	await page
		.getByRole('region', { name: 'Offline music' })
		.getByRole('button', { name: /^Held over/ })
		.click();
	await b('Pause').click();
	await b('Lyrics').click();
	await b('Seek to lyric We pass the harbour').click();
	await expect(page.getByRole('slider', { name: 'Playback position' })).toHaveValue('6');
	await expect(lyrics.locator('[aria-current=true]')).toHaveText('We pass the harbour');
	expect(reads).toBe(1);
});

async function nativeOfflineBridge(
	page: Page,
	pausedTrack = false,
	platform: 'android' | 'ios' = 'android'
) {
	await page.addInitScript(
		({ preview, platform }) => {
			const methods: Record<string, string[]> = {
				App: ['getLaunchUrl', 'addListener', 'removeListener'],
				SecureStorage: ['internalGetItem', 'internalSetItem', 'internalRemoveItem'],
				DNRead: ['read', 'cancel'],
				DNPlaylistExport: ['saveDiagnostics', 'shareDiagnostics'],
				DNOffline: [
					'metadataTargets',
					'applyMetadata',
					'resumeManual',
					'options',
					'snapshot',
					'configure',
					'syncCollections',
					'refreshMetadata',
					'diagnostics',
					'shareDiagnostics',
					'saveDiagnostics',
					'addListener',
					'removeListener',
					'historySettings',
					'cancelAutomatic',
					'openDownloadNotificationSettings',
					'takeDownloadNotification',
					'downloadNotificationSettings'
				],
				DNPlayer: [
					'command',
					'restore',
					'getState',
					'signalPath',
					'addListener',
					'removeListener',
					'setSession',
					'configure'
				]
			};
			const secure = new Map<string, string>();
			let settings: Record<string, unknown> = {
				autoDownload: platform === 'android' ? 'favorites' : 'off',
				cacheMiB: 512,
				downloadMiB: 512,
				offlineOnly: false,
				autoCache: false,
				unmeteredOnly: true
			};
			Object.assign(window, {
				...(platform === 'ios'
					? { webkit: { messageHandlers: { bridge: {} } } }
					: { androidBridge: {} }),
				Capacitor: {
					PluginHeaders: Object.entries(methods).map(([name, list]) => ({
						name,
						methods: list.map((name) => ({
							name,
							rtype: name === 'addListener' ? 'callback' : 'promise'
						}))
					})),
					nativeCallback: (_plugin: string, _method: string, args: { eventName: string }) =>
						args.eventName,
					nativePromise: async (
						plugin: string,
						method: string,
						args: Record<string, unknown> = {}
					) => {
						if (plugin === 'SecureStorage') {
							if (method === 'internalSetItem')
								secure.set(String(args.prefixedKey), String(args.data));
							if (method === 'internalRemoveItem') secure.delete(String(args.prefixedKey));
							return { data: secure.get(String(args.prefixedKey)) ?? null, success: true };
						}
						if (plugin === 'DNRead') {
							if (method === 'cancel') return {};
							const headers = new Headers();
							if (typeof args.token === 'string' && args.token)
								headers.set('Authorization', 'Bearer ' + args.token);
							if (typeof args.contentType === 'string')
								headers.set('Content-Type', args.contentType);
							const response = await fetch(String(args.url), {
								method: String(args.method ?? 'GET'),
								headers,
								body: typeof args.body === 'string' ? args.body : undefined
							});
							return {
								status: response.status,
								type: (response.headers.get('Content-Type') ?? '').split(';')[0],
								data: await response.text()
							};
						}
						if (
							plugin === (platform === 'ios' ? 'DNPlaylistExport' : 'DNOffline') &&
							(method === 'shareDiagnostics' || method === 'saveDiagnostics')
						) {
							sessionStorage.setItem(method, String(args.text));
							return { saved: true };
						}
						if (plugin === 'DNOffline') {
							if (method === 'downloadNotificationSettings')
								return {
									state: sessionStorage.getItem('notificationsAllowed') ? 'on' : 'undecided'
								};
							if (method === 'openDownloadNotificationSettings') {
								sessionStorage.setItem('notificationsAllowed', 'yes');
								return {};
							}
							if (method === 'takeDownloadNotification') {
								const pending = sessionStorage.getItem('pendingDownloadFor');
								sessionStorage.removeItem('pendingDownloadFor');
								sessionStorage.setItem('downloadTapOwner', JSON.stringify(args));
								return { open: !!pending && pending === args.userId };
							}
							if (method === 'metadataTargets')
								return {
									targets: [
										{ id: 't0', album: 'evening', version: 'revision0' },
										{ id: 'missing', album: '', version: 'old' }
									]
								};
							if (method === 'applyMetadata') {
								const updates = args.updates as {
									version: string;
									track: { id: string; rating: number };
								}[];
								sessionStorage.setItem('appliedRefresh', JSON.stringify(updates));
								return { updated: updates.map((u) => u.track.id) };
							}
							if (method === 'refreshMetadata') return { updated: 4, unavailable: 1 };
							if (method === 'diagnostics') return { text: '{"cachedTracks":4}' };
							if (method === 'configure') {
								settings = args.options as Record<string, unknown>;
								sessionStorage.setItem('offlineFixtureOptions', JSON.stringify(settings));
								sessionStorage.setItem('offlineFixtureCleanup', String(args.clearUnpinned));
							}
							if (method === 'snapshot') return { items: [], options: settings };
							if (method === 'syncCollections') return { saved: 0 };
							return settings;
						}
						if (plugin === 'DNPlayer' && method === 'signalPath')
							return JSON.parse(sessionStorage.getItem('fixtureSignalPath') ?? '{}');
						if (
							plugin === 'DNPlayer' &&
							preview &&
							(method === 'getState' || method === 'restore')
						) {
							sessionStorage.setItem(
								'nativeSnapshots',
								String(Number(sessionStorage.getItem('nativeSnapshots') || 0) + 1)
							);
							return {
								tracks: [
									{
										id: 't0',
										title: 'Held over',
										artist: 'North',
										album: 'Pacific Lines',
										streamUrl: '/api/v3/stream/local/t0'
									}
								],
								index: 0,
								playing: false,
								position: 0,
								duration: 190,
								quality: { format: 'ALAC', sampleRate: 96000, bitDepth: 24, channels: 2 },
								repeat: 'off'
							};
						}
						return {
							tracks: [],
							index: -1,
							playing: false,
							position: 0,
							duration: 0,
							shuffle: false,
							repeat: 0
						};
					}
				}
			});
		},
		{ preview: pausedTrack, platform }
	);
}

test('iPhone signal path labels the audio session separately from the hi-res stream', async ({
	page
}) => {
	await fixture(page);
	await nativeOfflineBridge(page, true, 'ios');
	await login(page);
	await page.evaluate(() =>
		sessionStorage.setItem(
			'fixtureSignalPath',
			JSON.stringify({
				id: 't0',
				route: 'usb',
				destination: 'Review DAC',
				outputRate: 48000,
				outputChannels: 2
			})
		)
	);
	await page.getByRole('button', { name: 'Open player for Held over' }).click();
	await page.getByRole('button', { name: 'More actions', exact: true }).click();
	await page.getByText('Playback options', { exact: true }).click();
	await page.getByRole('button', { name: 'Signal path', exact: true }).click();
	const dialog = page.getByRole('dialog', { name: 'Signal path' });
	await expect(dialog.getByText('ALAC · 96 kHz · 24-bit', { exact: true })).toBeVisible();
	const output = dialog
		.locator('section')
		.filter({ has: page.getByRole('heading', { name: 'Output device' }) });
	await expect(output.getByText('Audio session sample rate', { exact: true })).toBeVisible();
	await expect(output.getByText('48 kHz', { exact: true })).toBeVisible();
	await expect(output.getByText('Output channels', { exact: true })).toBeVisible();
	await expect(output.getByText('Review DAC', { exact: false })).toBeVisible();
	await expect(output.getByText('App output format', { exact: true })).toHaveCount(0);
});

test('Android keeps source, quality and read-ahead independent and requires a reviewed diagnostic export', async ({
	page
}) => {
	await fixture(page);
	await page.route(server + '/api/v3/library/artists**', (route) =>
		route.fulfill({ json: { items: [{ id: 'north', name: 'North' }], total: 1, next: null } })
	);
	await nativeOfflineBridge(page);
	await login(page);
	await options(page, 'Download preferences');
	await expect(
		page.getByRole('button', { name: 'Stop keeping Favorite songs offline' })
	).toBeVisible();
	await switchSettingsPage(page, 'Offline mode and playback cache');
	await chooseOption(page.getByRole('combobox', { name: 'Wi-Fi tracks ahead' }), '5');
	await chooseOption(page.getByRole('combobox', { name: 'Cellular tracks ahead' }), '1');
	await chooseOption(page.getByRole('combobox', { name: 'Cellular read-ahead speed' }), '128');
	await expect(
		page.getByText('Cellular read-ahead uses mobile data', { exact: false })
	).toBeVisible();
	await switchSettingsPage(page, 'Device storage');
	await page.getByRole('button', { name: 'Refresh saved music' }).click();
	await expect(page.getByText('Updated 4 tracks. 1 unavailable on DN.')).toBeVisible();
	await expect(page.getByRole('button', { name: 'Share report' })).toHaveCount(0);
	await expect(page.getByRole('button', { name: 'Review report' })).toHaveCount(0);
	await switchSettingsPage(page, 'Troubleshooting');
	await page.getByRole('button', { name: 'Review report' }).click();
	await expect(page.locator('pre').filter({ hasText: '"cachedTracks":4' })).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('shareDiagnostics'))).toBeNull();
	await page.getByRole('button', { name: 'Save file' }).click();
	expect(await page.evaluate(() => sessionStorage.getItem('saveDiagnostics'))).toBe(
		'{"cachedTracks":4}'
	);
	await page.getByRole('button', { name: 'Share report' }).click();
	expect(await page.evaluate(() => sessionStorage.getItem('shareDiagnostics'))).toBe(
		'{"cachedTracks":4}'
	);
	await switchSettingsPage(page, 'Download preferences');
	await chooseOption(page.getByRole('combobox', { name: 'File format' }), 'opus');
	await chooseOption(page.getByRole('combobox', { name: 'Download bitrate' }), '96');
	const open = page.getByRole('button', { name: 'Keep a collection offline' });
	const sheet = page.getByRole('dialog', { name: 'Keep a collection offline' });
	const draft = () => sheet.getByRole('button', { name: 'North', exact: true });
	await open.click();
	await expect(sheet.getByRole('button', { name: 'Save', exact: true })).toBeDisabled();
	await chooseOption(sheet.getByRole('combobox', { name: 'Collection type' }), 'artist');
	await sheet.getByRole('searchbox', { name: 'Find an artist' }).fill('Nor');
	await draft().click();
	await expect(draft()).toHaveAttribute('aria-pressed', 'true');
	await expect(page.getByRole('button', { name: 'Stop keeping North offline' })).toHaveCount(0);
	await sheet.getByRole('button', { name: 'Cancel', exact: true }).click();
	await expect(sheet).toHaveCount(0);
	await open.click();
	await sheet.getByRole('searchbox', { name: 'Find an artist' }).fill('Nor');
	await draft().click();
	await sheet.getByRole('button', { name: 'Save', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Stop keeping North offline' })).toBeVisible();
	const stored = await page.evaluate(() =>
		JSON.parse(sessionStorage.getItem('offlineFixtureOptions') || '{}')
	);
	expect(stored.autoDownload).toBe('off');
	expect([stored.readAheadWifi, stored.readAheadCellular, stored.readAheadCellularKiBps]).toEqual([
		5, 1, 128
	]);
	expect(stored.downloadQuality).toEqual({ format: 'opus', rate: 96 });
	expect(stored.offlinePins.map((p: { kind: string }) => p.kind)).toEqual(['favorites', 'artist']);
	await page.getByRole('button', { name: 'Stop keeping Favorite songs offline' }).click();
	await page.getByRole('button', { name: 'Stop keeping North offline' }).click();
	await expect(page.getByRole('button', { name: 'Stop keeping North offline' })).toHaveCount(0);
	expect(await page.evaluate(() => sessionStorage.getItem('offlineFixtureCleanup'))).toBe('true');
});

test('a paused Android player keeps the same lyrics panel and reading position across native snapshots and refresh', async ({
	page
}) => {
	await fixture(page);
	await nativeOfflineBridge(page, true);
	let reads = 0;
	let finishRefresh: (() => void) | undefined;
	await page.route(server + '/api/v3/library/tracks/t0/lyrics', async (route) => {
		reads++;
		if (reads === 2)
			await new Promise<void>((r) => {
				finishRefresh = r;
			});
		await route.fulfill({
			json: {
				is_synced: true,
				lines: Array.from({ length: 100 }, (_, i) => ({ text: 'Lyric ' + i, start_seconds: i }))
			}
		});
	});
	await login(page);
	await page.getByRole('button', { name: 'Open player for Held over' }).click();
	await page.getByRole('button', { name: 'Lyrics', exact: true }).click();
	const lines = page.getByRole('region', { name: 'Timed lyrics' });
	await expect(lines).toBeVisible();
	await lines.hover();
	await page.mouse.wheel(0, 350);
	await expect(page.getByRole('button', { name: 'Follow current line' })).toBeVisible();
	await expect.poll(() => lines.evaluate((el) => el.scrollTop)).toBeGreaterThan(250);
	const node = await lines.elementHandle();
	const count = () => page.evaluate(() => Number(sessionStorage.getItem('nativeSnapshots')));
	const start = await count();
	await expect.poll(count).toBeGreaterThan(start + 1);
	await expect(page.getByRole('button', { name: 'Follow current line' })).toBeVisible();
	expect(await node!.evaluate((el) => el.isConnected && el.scrollTop > 250)).toBe(true);
	expect(reads).toBe(1);
	await page.getByRole('button', { name: 'Refresh lyrics' }).click();
	try {
		await expect.poll(() => reads).toBe(2);
		expect(await node!.evaluate((el) => el.isConnected && el.scrollTop > 250)).toBe(true);
	} finally {
		finishRefresh?.();
	}
	await expect(page.getByRole('button', { name: 'Refresh lyrics' })).toBeEnabled();
	expect(await node!.evaluate((el) => el.isConnected && el.scrollTop > 250)).toBe(true);
});

test('iPhone refreshes saved metadata and previews its diagnostic report before opening Files or Share', async ({
	page
}) => {
	await fixture(page);
	await nativeOfflineBridge(page, false, 'ios');
	await login(page);
	await options(page);
	await chooseOption(page.getByRole('combobox', { name: 'Wi-Fi tracks ahead' }), '2');
	await chooseOption(page.getByRole('combobox', { name: 'Wi-Fi read-ahead speed' }), '128');
	await switchSettingsPage(page, 'Download preferences');
	await expect(page.getByLabel('Save artwork and lyrics with downloads')).toBeChecked();
	await switchSettingsPage(page, 'Device storage');
	await page.getByRole('button', { name: 'Refresh saved music' }).click();
	await expect(
		page.getByRole('status').filter({ hasText: 'Updated 1 track. 1 unavailable on DN.' })
	).toBeVisible();
	const applied = await page.evaluate(() =>
		JSON.parse(sessionStorage.getItem('appliedRefresh') ?? '[]')
	);
	expect(applied).toMatchObject([
		{ version: 'revision0', track: { id: 't0', title: 'Held over', rating: 5 } }
	]);
	await expect(page.getByRole('button', { name: 'Save file' })).toHaveCount(0);
	await expect(page.getByRole('button', { name: 'Review report' })).toHaveCount(0);
	await switchSettingsPage(page, 'Troubleshooting');
	await page.getByRole('button', { name: 'Review report' }).click();
	await expect(page.locator('pre')).toHaveText('{"cachedTracks":4}');
	await page.getByRole('button', { name: 'Save file' }).click();
	await page.getByRole('button', { name: 'Share report' }).click();
	expect(
		await page.evaluate(() => [
			sessionStorage.getItem('saveDiagnostics'),
			sessionStorage.getItem('shareDiagnostics')
		])
	).toEqual(['{"cachedTracks":4}', '{"cachedTracks":4}']);
});

test('iPhone asks for notification permission on demand and opens downloads for the signed-in listener', async ({
	page
}) => {
	await fixture(page);
	await nativeOfflineBridge(page, false, 'ios');
	await login(page);
	await options(page, 'Download preferences');
	const notify = page.getByLabel('Notify when a download batch finishes');
	await expect(notify).not.toBeChecked();
	await notify.check();
	expect(await page.evaluate(() => sessionStorage.getItem('notificationsAllowed'))).toBeNull();
	await expect
		.poll(() =>
			page.evaluate(
				() => JSON.parse(sessionStorage.getItem('offlineFixtureOptions') ?? '{}').notifyDownloads
			)
		)
		.toBe(true);
	await page.getByRole('button', { name: 'Allow iPhone notifications' }).click();
	await expect(
		page.getByRole('status').filter({ hasText: 'Notifications are allowed on this iPhone.' })
	).toBeVisible();
	const tap = (account: string) =>
		page.evaluate((user) => {
			sessionStorage.setItem('pendingDownloadFor', user);
			window.dispatchEvent(new Event('dn-download-notification'));
		}, account);
	await tap('other listener');
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('pendingDownloadFor')))
		.toBeNull();
	await expect(notify).toBeVisible();
	await tap('listener');
	await expect(page.getByRole('heading', { name: 'Offline music', exact: true })).toBeVisible();
	expect(
		await page.evaluate(() => JSON.parse(sessionStorage.getItem('downloadTapOwner') ?? '{}'))
	).toEqual({ serverUrl: server, userId: 'listener' });
});
