import { minimizePlayer } from './fixtures/minimizePlayer';
import { chooseOption } from './fixtures/inlineChoice';
import { expect, test as base, type Page } from '@playwright/test';
import { touchRange } from './fixtures/touchRange';
import type { ManualStatus } from '../src/lib/offline/nativeMedia';

const test = base.extend<{ nativePlatform: 'android' | 'ios' }>({
	nativePlatform: ['android', { option: true }]
});
test.beforeEach(async ({ page, nativePlatform }) => {
	await page.addInitScript((platform) => {
		const listeners = new Map<string, (event: { url: string }) => void>();
		const plugins: Record<string, string[]> = {
			App: ['getLaunchUrl', 'addListener', 'removeListener'],
			Browser: ['open', 'close'],
			DNOutputs: ['choose'],
			SecureStorage: ['internalGetItem', 'internalSetItem', 'internalRemoveItem'],
			DNRead: ['read', 'cancel'],
			CapacitorHttp: ['request'],
			DNLauncher: [
			'setPlayerScreenOn',
				'takeSharedSong',
				'takePlayerNotification',
				'pinPlaylist',
				'playlistPinned',
				'takePlaylist',
				'clearShortcuts'
			],
			DNOffline: [
				'snapshot',
				'options',
				'historySettings',
				'setOfflineHistory',
				'discardOfflineHistory',
				'manualStatus',
				'takeDownloadNotification',
				'downloadNotificationSettings',
				'openDownloadNotificationSettings',
				'enqueueManual',
				'cancelManual',
				'retryManual',
				'addListener',
				'removeListener',
				'cancelAutomatic',
				'resumeManual',
				'canSyncCollections',
				'planCollections',
				'configure',
				'save',
				'cancelTransfer'
			],
			DNPlayer: [
				'songTransition',
				'getEqualizer',
				'soundSettings',
				'autoplaySetting',
				'getTrackFade',
				'getStreamNetwork',
				'getState',
				'command',
				'restore',
				'outputState',
				'googleCast',
				'findOutputs',
				'findCastOutputs',
				'castTo',
				'stopCasting'
			]
		};
		Object.assign(window, {
			...(platform === 'ios'
				? { webkit: { messageHandlers: { bridge: {} } } }
				: { androidBridge: {} }),
			deliverLink: (url: string) => listeners.get('appUrlOpen')?.({ url }),
			pressAndroidBack: () => listeners.get('backButton')?.({ url: '' }),
			Capacitor: {
				PluginHeaders: Object.entries(plugins).map(([name, methods]) => ({
					name,
					methods: methods.map((method) => ({
						name: method,
						rtype: method === 'addListener' ? 'callback' : 'promise'
					}))
				})),
				nativeCallback: (
					_plugin: string,
					_method: string,
					opts: { eventName: string },
					cb: (value: { url: string }) => void
				) => {
					listeners.set(opts.eventName, cb);
					return opts.eventName;
				},
				nativePromise: async (
					plugin: string,
					method: string,
					opts: Record<string, string> = {}
				) => {
					if (plugin === 'App') {
						if (method === 'getLaunchUrl' && sessionStorage.getItem('launch-url'))
							return { url: sessionStorage.getItem('launch-url') };
						if (method === 'removeListener') listeners.delete(opts.eventName);
						return undefined;
					}

					if (plugin === 'SecureStorage') {
						if (method === 'internalSetItem') sessionStorage.setItem(opts.prefixedKey, opts.data);
						if (method === 'internalRemoveItem') sessionStorage.removeItem(opts.prefixedKey);
						return { data: sessionStorage.getItem(opts.prefixedKey), success: true };
					}
					if (plugin === 'DNOffline') {
						if (
							method === 'downloadNotificationSettings' ||
							method === 'openDownloadNotificationSettings'
						) {
							if (Object.keys(opts).length)
								throw Error('Android notification settings need no account');
							if (method === 'downloadNotificationSettings')
								return { state: sessionStorage.getItem('notification-state') ?? 'appOff' };
							sessionStorage.setItem('opened-notification-settings', '1');
							return;
						}
						if (method === 'takeDownloadNotification') {
							if (Object.keys(opts).length) throw Error('A notification tap needs no account data');
							const open = sessionStorage.getItem('notification-tap') === '1';
							if (open) {
								sessionStorage.removeItem('notification-tap');
								sessionStorage.setItem(
									'notification-opens',
									String(Number(sessionStorage.getItem('notification-opens')) + 1)
								);
							}
							return { open };
						}
						if (['manualStatus', 'enqueueManual', 'retryManual', 'cancelManual'].includes(method)) {
							if (
								opts.serverUrl !== 'https://library.example/dn' ||
								opts.userId !== 'fixture-id' ||
								'token' in opts
							)
								throw Error('Wrong download account');
							const empty: ManualStatus = {
								state: 'idle',
								total: 0,
								saved: 0,
								pending: 0,
								failed: 0,
								lastError: ''
							};
							const before: ManualStatus =
								JSON.parse(sessionStorage.getItem('download-queue') ?? 'null') ?? empty;
							let status = before;
							if (method === 'enqueueManual') {
								const tracks = opts.tracks as unknown as { id: string; streamUrl: string }[];
								if (
									tracks.length !== 1 ||
									tracks[0].id !== 'saved' ||
									tracks[0].streamUrl !== '/api/v3/stream/local/saved'
								)
									throw Error('Invalid retained song');
								status = { ...empty, state: 'waitingOffline', pending: 1, total: 1 };
							}
							if (method === 'retryManual')
								status = {
									...empty,
									state: 'queued',
									total: before.total,
									pending: before.failed + before.pending,
									saved: before.saved
								};
							if (method === 'cancelManual') {
								status = empty;
								sessionStorage.setItem(
									'cancel-downloads',
									String(1 + Number(sessionStorage.getItem('cancel-downloads')))
								);
							}
							if (method !== 'manualStatus') {
								sessionStorage.setItem('download-queue', JSON.stringify(status));
								listeners.get('manualChanged')?.({ url: '' });
							}
							return method === 'enqueueManual'
								? {
										queued: before.pending ? 0 : 1,
										alreadyQueued: before.pending ? 1 : 0,
										saved: 0,
										failed: 0,
										status
									}
								: status;
						}
						if (method === 'canSyncCollections')
							return { permitted: sessionStorage.getItem('pin-network') !== 'blocked' };
						if (method === 'planCollections') {
							sessionStorage.setItem('planned-members', JSON.stringify(opts.members));
							return { ids: ['song-a', 'song-b'] };
						}
						if (method === 'save' && opts.collection) {
							const track = opts.track as unknown as { id: string };
							sessionStorage.setItem('saved-pin-' + track.id, 'yes');
							return;
						}
						const options = {
							offlinePins: JSON.parse(sessionStorage.getItem('fixture-pins') ?? '[]'),
							offlineOnly: sessionStorage.getItem('offline-only') === '1',
							autoDownload: 'off',
							downloadMiB: 512,
							autoCache: false,
							cacheMiB: 512,
							unmeteredOnly: true
						};
						if (method === 'options') return options;
						if (method === 'snapshot') return { items: [], options };
						if (
							['historySettings', 'setOfflineHistory', 'discardOfflineHistory'].includes(method)
						) {
							if (
								opts.serverUrl !== 'https://library.example/dn' ||
								opts.userId !== 'fixture-id' ||
								'token' in opts
							)
								throw Error('Unexpected offline history account');
							if (method === 'setOfflineHistory')
								sessionStorage.setItem('history-enabled', String(opts.enabled));
							if (method === 'discardOfflineHistory')
								sessionStorage.setItem('history-pending', '0');
							return {
								enabled: sessionStorage.getItem('history-enabled') !== 'false',
								pending: Number(sessionStorage.getItem('history-pending') ?? 2)
							};
						}
						return;
					}
					if (
						plugin === 'DNRead' &&
						(method === 'cancel' ||
							opts.kind === 'artwork' ||
							opts.kind === 'preview' ||
							new URL(opts.url).searchParams.get('buckets') === 'tracks')
					) {
						if (method === 'cancel') return {};
						if (['json', 'search'].includes(opts.kind) && new URL(opts.url).searchParams.get('buckets') === 'tracks')
							return {
								status: 200,
								type: 'application/json',
								data: JSON.stringify({
									link: 'no_match',
									albums: [],
									artists: [],
									tracks: [],
									track_status: 'ok'
								})
							};
						return { status: 404, type: 'application/json', data: '{}' };
					}
					if (plugin === 'DNLauncher') {
						if (method === 'setPlayerScreenOn') {
							sessionStorage.setItem('test-screen-on', String(opts.enabled));
							return {};
						}
						if (method === 'takeSharedSong') {
							const text = sessionStorage.getItem('shared-song');
							sessionStorage.removeItem('shared-song');
							return { text };
						}
						if (method === 'takePlayerNotification') {
							const open = sessionStorage.getItem('media-tap') === '1';
							sessionStorage.removeItem('media-tap');
							return { open };
						}
						if (
							opts.userId !== 'fixture-id' ||
							opts.serverUrl !== 'https://library.example/dn' ||
							'token' in opts
						)
							throw Error('Wrong shortcut account');
						if (method === 'playlistPinned')
							return { pinned: sessionStorage.getItem('pinned') === opts.id };
						if (method === 'pinPlaylist') {
							if (opts.remove) sessionStorage.removeItem('pinned');
							else sessionStorage.setItem('pinned', opts.id);
							return {};
						}
						if (method === 'clearShortcuts') {
							sessionStorage.removeItem('pinned');
							sessionStorage.removeItem('shortcut-launch');
							return {};
						}
						const id = sessionStorage.getItem('shortcut-launch');
						sessionStorage.removeItem('shortcut-launch');
						return { id };
					}
					if (plugin === 'DNOutputs' && method === 'choose') {
						sessionStorage.setItem('opened-airplay', JSON.stringify(opts));
						return;
					}
					if (plugin === 'Browser') {
						if (method === 'close') sessionStorage.setItem('browser-closed', '1');
						else sessionStorage.setItem('browser-url', opts.url);
						return;
					}
					if (plugin === 'DNPlayer') {
						if (method === 'songTransition') {
							if (
								opts.serverUrl !== 'https://library.example/dn' ||
								opts.userId !== 'fixture-id' ||
								opts.trackId !== 'saved'
							)
								throw Error('Wrong song or account');
							if (opts.mode) sessionStorage.setItem('song-fade-rule', JSON.stringify(opts));
							return JSON.parse(
								sessionStorage.getItem('song-fade-rule') ??
									'{"mode":"inherit","fadeInMs":0,"fadeOutMs":0}'
							);
						}
						if (method === 'getEqualizer')
							return {
								available: true,
								enabled: false,
								centers: [1000000],
								levels: [0],
								minimum: -1200,
								maximum: 1200,
								preset: ''
							};
						if (method === 'soundSettings') {
							if (opts.replayGain) sessionStorage.setItem('iphone-gain', opts.replayGain);
							return { speed: 1, replayGain: sessionStorage.getItem('iphone-gain') ?? 'off' };
						}
						if (method === 'getStreamNetwork') return { network: 'wifi' };
						if (method === 'getTrackFade') return { fadeInMs: 0, fadeOutMs: 0, smart: false };
						if (method === 'autoplaySetting') {
							if (opts.userId !== 'fixture-id') throw Error('Wrong autoplay account');
							if (opts.enabled !== undefined)
								sessionStorage.setItem('iphone-autoplay', String(opts.enabled));
							return { enabled: sessionStorage.getItem('iphone-autoplay') === 'true' };
						}

						if (method === 'command' && opts.action === 'toggle')
							sessionStorage.setItem('toggled-playback', '1');
						if (method === 'findOutputs' || method === 'findCastOutputs') {
							const scan = Number(sessionStorage.getItem(method)) + 1;
							sessionStorage.setItem(method, String(scan));
							const cast = method === 'findCastOutputs';
							return {
								devices: [
									{
										id: (cast ? 'cast-' : 'renderer-') + scan,
										key: cast ? 'cast-lounge' : 'dlna-kitchen',
										name: cast ? 'Fixture Chromecast' : 'Fixture receiver'
									}
								]
							};
						}
						if (method === 'castTo' || method === 'googleCast') {
							const cast = method === 'googleCast';
							const scan = sessionStorage.getItem(cast ? 'findCastOutputs' : 'findOutputs');
							if (
								Object.keys(opts).join() !== 'id' ||
								opts.id !== (cast ? 'cast-' : 'renderer-') + scan
							)
								throw Error('Expected the current discovery ID');
							sessionStorage.setItem('receiver', cast ? 'Fixture Chromecast' : 'Fixture receiver');
							sessionStorage.setItem('receiver-key', cast ? 'cast-lounge' : 'dlna-kitchen');
						}
						if (method === 'stopCasting') {
							sessionStorage.removeItem('receiver');
							sessionStorage.removeItem('receiver-key');
						}
						if (['outputState', 'castTo', 'googleCast', 'stopCasting'].includes(method))
							return {
								destination: sessionStorage.getItem('receiver') || '',
								key: sessionStorage.getItem('receiver-key') || undefined
							};
						const track = sessionStorage.getItem('restored-song');
						return {
							repeat: 'off',
							tracks: track
								? [
										{
											id: 'saved',
											title: track,
											artist: 'Strings',
											album: 'Nightfall',
											streamUrl: '/api/v3/stream/local/saved'
										}
									]
								: [],
							index: track ? 0 : -1,
							playing: false,
							position: track ? 41 : 0,
							duration: track ? 120 : 0,
							error: null
						};
					}
					if (plugin === 'DNRead' || plugin === 'CapacitorHttp') {
						const reply = (status: number, type: string, data?: string) => {
							if (plugin === 'DNRead') return { status, type, data };
							if (String(opts.disableRedirects) !== 'true')
								throw Error('Native requests must reject redirects.');
							return {
								status,
								headers: { 'content-type': type },
								data: data && type === 'application/json' ? JSON.parse(data) : data
							};
						};
						let data;
						const address = new URL(opts.url);
						const stock = address.hostname === 'stock.example';
						if (address.hostname === 'protected.example') {
							const key = 'capacitor-storage_dn.mobile.cloudflare.https://protected.example/music';
							const stored = JSON.parse(
								JSON.parse(sessionStorage.getItem(key) ?? 'null') ?? 'null'
							);
							if (
								![opts.url, opts.token, opts.body].every(
									(value) => !value?.includes('fixture-secret')
								) ||
								stored?.clientId !== 'fixture-id' ||
								stored?.clientSecret !== 'fixture-secret'
							)
								return reply(403, 'text/html', '');
						}
						if (address.pathname.endsWith('/auth/providers'))
							data =
								address.searchParams.get('client_id') === 'otohari' &&
								sessionStorage.getItem('device-enabled') === 'otohari'
									? {
											local: true,
											oidc: false,
											jellyfin: false,
											plex: false,
											device_authorization: true
										}
									: { local: stock, oidc: true, jellyfin: false, plex: false };
						else if (opts.url === 'https://library.example/dn/api/v3/auth/app-connect/device') {
							const form = new URLSearchParams(opts.body);
							if (
								opts.method !== 'POST' ||
								opts.token ||
								opts.contentType !== 'application/x-www-form-urlencoded' ||
								form.get('client_id') !== 'otohari'
							)
								throw Error('Invalid device grant request.');
							const mode = sessionStorage.getItem('device-initiation');
							if (mode === 'refused')
								return {
									status: 400,
									type: 'application/json',
									data: '{"error":"unauthorized_client"}'
								};
							data = {
								device_code: 'synthetic-device-code',
								user_code: 'LNMR-KTWD',
								verification_uri: 'https://library.example/dn/connect/device',
								verification_uri_complete:
									mode === 'foreign'
										? 'https://other.example/dn/connect/device'
										: 'https://library.example/dn/connect/device?user_code=LNMR-KTWD',
								expires_in: mode === 'short' ? 2 : 600,
								interval: 5
							};
						} else if (
							opts.url === 'https://library.example/dn/api/v3/auth/app-connect/token' &&
							new URLSearchParams(opts.body).get('grant_type') ===
								'urn:ietf:params:oauth:grant-type:device_code'
						) {
							const form = new URLSearchParams(opts.body);
							if (
								opts.method !== 'POST' ||
								opts.token ||
								opts.contentType !== 'application/x-www-form-urlencoded' ||
								Array.from(form.keys()).sort().join() !== 'client_id,device_code,grant_type' ||
								form.get('client_id') !== 'otohari' ||
								form.get('device_code') !== 'synthetic-device-code'
							)
								throw Error('Invalid device token poll.');
							sessionStorage.setItem(
								'device-polls',
								String(Number(sessionStorage.getItem('device-polls')) + 1)
							);
							if (sessionStorage.getItem('device-poll') === 'hold')
								await new Promise<void>((resolve) =>
									window.addEventListener('fixture-approve-device', () => resolve(), { once: true })
								);
							const status = sessionStorage.getItem('device-poll') ?? 'authorization_pending';
							if (status === 'offline') throw Error('Server unreachable.');
							if (status !== 'approved')
								return {
									status: 400,
									type: 'application/json',
									data: JSON.stringify({ error: status })
								};
							data = {
								credential_kind: 'device_session',
								token_type: 'Bearer',
								access_token: 'synthetic-device-session'
							};
						} else if (opts.url === 'https://library.example/dn/api/v3/auth/app-connect/token') {
							const launched = new URL(sessionStorage.getItem('browser-url')!);
							const form = new URLSearchParams(opts.body);
							const verifier = form.get('code_verifier') ?? '';
							const digest = await crypto.subtle.digest(
								'SHA-256',
								new TextEncoder().encode(verifier)
							);
							const challenge = btoa(String.fromCharCode(...new Uint8Array(digest)))
								.replaceAll('+', '-')
								.replaceAll('/', '_')
								.replace(/=+$/, '');
							if (
								opts.method !== 'POST' ||
								opts.contentType !== 'application/x-www-form-urlencoded' ||
								form.get('grant_type') !== 'authorization_code' ||
								form.get('code') !== 'x'.repeat(43) ||
								form.get('redirect_uri') !== 'app.droppedneedle.mobile://connect' ||
								form.get('client_id') !== 'otohari' ||
								!verifier ||
								challenge !== launched.searchParams.get('code_challenge') ||
								launched.searchParams.has('code_verifier')
							)
								throw Error('Invalid App Connect token trade.');
							const trades = Number(sessionStorage.getItem('code-trades') || 0) + 1;
							sessionStorage.setItem('code-trades', String(trades));
							if (trades > 1)
								return {
									status: 400,
									type: 'application/json',
									data: JSON.stringify({ error: 'invalid_grant' })
								};
							data = {
								token_type: 'Bearer',
								credential_kind: sessionStorage.getItem('credential-kind') || 'device_session',
								access_token: 'synthetic-device-session',
								expires_in: 2592000,
								username: 'listener'
							};
						} else if (opts.url.endsWith('/me')) {
							if (sessionStorage.getItem('proxy-denied'))
								return reply(401, 'text/html', '');
							if (sessionStorage.getItem('hold-profile')) {
								await new Promise<void>((resolve) => {
									window.addEventListener('release-profile', () => resolve(), { once: true });
								});
							}
							if (!sessionStorage.getItem('reconnected')) throw new Error('Server unreachable.');
							data = { id: 'fixture-id', display_name: 'Listener' };
						} else if (opts.url.endsWith('/auth/logout')) {
							if (sessionStorage.getItem('logout-unconfirmed')) throw Error('Connection lost.');
							sessionStorage.setItem('revoked-device', '1');
							return reply(204, '');
						} else if (opts.method === 'GET' && opts.url.endsWith('/me/appearance'))
							data = { theme: null, custom_css: null };
						else if (opts.url.endsWith('/me/section-prefs'))
							data = { pages: { home: [], discover: [] } };
						else if (
							opts.method === 'GET' &&
							(opts.url.endsWith('/home') || opts.url.endsWith('/discover'))
						)
							data = { sections: [] };
						else if (opts.url.endsWith('/playlists'))
							data = {
								playlists: [
									{
										id: 'night',
										name: 'Night drive',
										cover_urls: [],
										track_count: 0,
										is_owner: true
									}
								]
							};
						else if (opts.url.endsWith('/playlists/night'))
							data = {
								id: 'night',
								name: 'Night drive',
								cover_urls: [],
								track_count: 0,
								is_owner: true,
								is_redacted: false,
								tracks: []
							};
						else if (
							sessionStorage.getItem('fixture-pins') &&
							opts.url.includes('/library/tracks?')
						) {
							const query = new URL(opts.url).searchParams;
							let ids = ['song-a'];
							if (query.has('artist_id')) ids = ['song-a', 'song-b'];
							data = {
								items: ids.map((id) => ({
									id,
									title: id,
									artist_name: 'Dawn',
									album_title: 'Night',
									album_id: 'a'
								})),
								total: ids.length,
								next: null
							};
						} else if (opts.url.includes('/library/albums')) data = { items: [], next: null };
						else throw new Error('Unexpected test request.');
						return reply(200, 'application/json', JSON.stringify(data));
					}
					throw new Error('Unexpected native call.');
				}
			}
		});
		window.addEventListener('fixture-system-resume', () => listeners.get('resume')?.({ url: '' }));
		window.addEventListener('fixture-download-update', () =>
			listeners.get('manualChanged')?.({ url: '' })
		);
	}, nativePlatform);
});

test('Android offers stock App Connect, web access, and password sign-in for OIDC servers', async ({
	page
}) => {
	await page.goto('/');
	await page.getByLabel('Server address').fill('https://stock.example/music');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	const guidance = page.getByText('Browser sign-in requires DroppedNeedle 3.2', { exact: false });
	await expect(guidance).toContainText('Settings → Connect Apps');
	await expect(page.getByRole('button', { name: 'Continue in browser' })).toBeVisible();
	await expect(page.locator('input[type="password"]')).toHaveCount(0);
	await page.getByRole('button', { name: 'Open web player' }).click();
	expect(await page.evaluate(() => sessionStorage.getItem('browser-url'))).toBe(
		'https://stock.example/music/'
	);
	await page.getByRole('button', { name: 'Use DroppedNeedle password' }).click();
	await expect(page.getByLabel('DroppedNeedle username')).toBeVisible();
	await expect(page.getByLabel('DroppedNeedle password')).toBeVisible();
});

test('Cloudflare service tokens are saved per HTTPS server before Android discovers sign-in', async ({
	page
}) => {
	await page.goto('/');
	await page.getByLabel('Server address').fill('https://protected.example/music/');
	await page.getByText('Proxy authentication', { exact: true }).click();
	await expect(
		page.getByText('For a server protected by Cloudflare Access', { exact: false })
	).toBeVisible();
	await page.getByLabel('Client ID').fill('fixture-id');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await expect(
		page.getByText('Enter both Cloudflare Access values without spaces or line breaks.')
	).toBeVisible();
	await page.getByLabel('Client secret').fill('fixture-secret');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Continue in browser' })).toBeVisible();
	await page.getByRole('button', { name: 'Open web player' }).click();
	expect(await page.evaluate(() => sessionStorage.getItem('browser-url'))).toBe(
		'https://protected.example/music/'
	);
	await page.getByRole('button', { name: 'Change', exact: true }).click();
	if (!(await page.getByLabel('Client secret').isVisible())) {
		await page.getByText('Proxy authentication', { exact: true }).click();
	}
	await expect(page.getByLabel('Client secret')).toHaveValue('');
	await page.getByRole('button', { name: 'Forget saved token' }).click();
	await expect(page.getByText('Saved Cloudflare Access token removed.')).toBeVisible();
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await expect(page.getByText('DroppedNeedle returned HTTP 403.')).toBeVisible();
});

async function beginDeviceSignIn(page: Page, mode = 'normal') {
	await page.clock.install();
	await page.goto('/');
	await page.evaluate((mode) => {
		sessionStorage.setItem('device-enabled', 'otohari');
		sessionStorage.setItem('device-initiation', mode);
	}, mode);
	await page.getByLabel('Server address').fill('https://library.example/dn');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByRole('button', { name: 'Sign in with a code' }).click();
}

test('device approval uses the selected server and preserves the poll delay across relaunch', async ({
	page
}) => {
	await beginDeviceSignIn(page);
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.getByRole('button', { name: 'Open approval page' }).click();
	expect(await page.evaluate(() => sessionStorage.getItem('browser-url'))).toBe(
		'https://library.example/dn/connect/device?user_code=LNMR-KTWD'
	);
	const polls = () => page.evaluate(() => Number(sessionStorage.getItem('device-polls')));
	expect(await polls()).toBe(0);
	await page.evaluate(() => sessionStorage.setItem('device-poll', 'slow_down'));
	await page.clock.runFor(5_000);
	await expect.poll(polls).toBe(1);
	await page.evaluate(() => {
		sessionStorage.setItem('device-poll', 'approved');
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('launch-url', 'app.droppedneedle.mobile://connect?state=old');
	});
	await page.reload();
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.clock.runFor(5_000);
	expect(await polls()).toBe(1);
	await page.clock.runFor(6_000);
	await expect(page.getByRole('button', { name: 'Open approval page' })).toHaveCount(0);
	expect(await polls()).toBe(2);
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
});

test('device denial clears the pending grant and stops polling', async ({ page }) => {
	await beginDeviceSignIn(page);
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.evaluate(() => sessionStorage.setItem('device-poll', 'access_denied'));
	await page.clock.runFor(5_000);
	await expect(page.getByRole('alert')).toHaveText('Device sign-in was declined on your server.');
	await expect(page.getByRole('button', { name: 'Sign in with a code' })).toBeVisible();
	await page.clock.runFor(10_000);
	expect(await page.evaluate(() => sessionStorage.getItem('device-polls'))).toBe('1');
});

test('device sign-in backs off after a lost connection and resumes when the server returns', async ({
	page
}) => {
	await beginDeviceSignIn(page);
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.evaluate(() => sessionStorage.setItem('device-poll', 'offline'));
	await page.clock.runFor(5_000);
	const status = page.getByText('Trying to reconnect to your server…');
	await expect(status).toBeVisible();
	await page.evaluate(() => sessionStorage.removeItem('device-poll'));
	await page.clock.runFor(5_000);
	await expect(status).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('device-polls'))).toBe('1');
	await page.clock.runFor(6_000);
	await expect(status).toHaveCount(0);
	expect(await page.evaluate(() => sessionStorage.getItem('device-polls'))).toBe('2');
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
});

test('an expired device grant stops before making another request', async ({ page }) => {
	await beginDeviceSignIn(page, 'short');
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.clock.runFor(3_000);
	await expect(page.getByRole('alert')).toHaveText('This sign-in has expired. Start again.');
	expect(await page.evaluate(() => sessionStorage.getItem('device-polls'))).toBeNull();
});

test('cancelling during a device poll revokes a late session', async ({ page }) => {
	await beginDeviceSignIn(page);
	await expect(page.getByText('LNMR-KTWD')).toBeVisible();
	await page.evaluate(() => sessionStorage.setItem('device-poll', 'hold'));
	await page.clock.runFor(5_000);
	await expect.poll(() => page.evaluate(() => sessionStorage.getItem('device-polls'))).toBe('1');
	await page.getByRole('button', { name: 'Cancel', exact: true }).click();
	await page.evaluate(() => {
		sessionStorage.setItem('device-poll', 'approved');
		window.dispatchEvent(new Event('fixture-approve-device'));
	});
	await expect.poll(() => page.evaluate(() => sessionStorage.getItem('revoked-device'))).toBe('1');
	await expect(page.getByRole('button', { name: 'Sign in with a code' })).toBeVisible();
});

for (const [mode, error] of [
	['foreign', 'Your server returned an invalid device sign-in response.'],
	['refused', 'Your server refused device sign-in. Check its Connect Apps settings.']
]) {
	test(`device initiation does not open the browser after a ${mode} reply`, async ({ page }) => {
		await beginDeviceSignIn(page, mode);
		await expect(page.getByRole('alert')).toHaveText(error);
		await expect(page.getByRole('button', { name: 'Open approval page' })).toHaveCount(0);
		expect(await page.evaluate(() => sessionStorage.getItem('browser-url'))).toBeNull();
	});
}

test('OtoHari keeps browser sign-in when device linking is enabled for a different client', async ({
	page
}) => {
	await page.goto('/');
	await page.evaluate(() => sessionStorage.setItem('device-enabled', 'television'));
	await page.getByLabel('Server address').fill('https://library.example/dn');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Continue in browser' })).toBeVisible();
	await expect(page.getByRole('button', { name: 'Sign in with a code' })).toHaveCount(0);
});

async function beginSignIn(page: Page) {
	await page.goto('/');
	await page.getByLabel('Server address').fill('https://library.example/dn');
	await page.getByRole('button', { name: 'Continue', exact: true }).click();
	await page.getByRole('button', { name: 'Continue in browser' }).click();
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('browser-url')))
		.not.toBeNull();
	const launched = await page.evaluate(() => sessionStorage.getItem('browser-url'));
	const entry = new URL(launched!);
	expect(entry.origin + entry.pathname).toBe('https://library.example/dn/connect');
	expect(entry.searchParams.get('client_id')).toBe('otohari');
	expect(entry.searchParams.get('redirect_uri')).toBe('app.droppedneedle.mobile://connect');
	expect(entry.searchParams.get('response_type')).toBe('code');
	expect(entry.searchParams.get('code_challenge_method')).toBe('S256');
	expect(entry.searchParams.get('code_challenge')).toMatch(/^[A-Za-z0-9_-]{43}$/);
	expect(entry.searchParams.get('state')).toMatch(/^[A-Za-z0-9_-]{43}$/);
	return entry;
}

async function deliver(page: Page, url: string) {
	await page.evaluate((value) => {
		(window as unknown as { deliverLink(url: string): void }).deliverLink(value);
	}, url);
}

async function deliverApproval(page: Page, cold = false) {
	const entry = await beginSignIn(page);
	const reply = new URL(entry.searchParams.get('redirect_uri')!);
	reply.search = new URLSearchParams({
		state: entry.searchParams.get('state')!,
		code: 'x'.repeat(43)
	}).toString();
	if (cold) {
		await page.evaluate((url) => sessionStorage.setItem('launch-url', url), reply.href);
		await page.reload();
	} else {
		await deliver(page, reply.href);
	}
	return entry.href;
}

test('Android ignores a different callback target, mismatched or duplicate state, and honours a valid denial', async ({
	page
}) => {
	const entry = await beginSignIn(page);
	const state = entry.searchParams.get('state')!;
	const base = 'app.droppedneedle.mobile://connect';
	const query = 'code=' + 'x'.repeat(43) + '&state=' + state;
	for (const url of [
		base + '/path?' + query,
		base + '?' + query + '&state=' + state,
		base + '?' + query + 'wrong'
	]) {
		await deliver(page, url);
	}
	await deliver(page, base + '?error=access_denied&state=' + state);
	await expect(page.getByRole('alert')).toContainText('cancelled');
	expect(await page.evaluate(() => sessionStorage.getItem('code-trades'))).toBeNull();
});

test('Android exchanges a cold-start callback once when a warm duplicate also arrives', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	const entry = await beginSignIn(page);
	const reply = new URL(entry.searchParams.get('redirect_uri')!);
	reply.search = new URLSearchParams({
		state: entry.searchParams.get('state')!,
		code: 'x'.repeat(43)
	}).toString();
	await page.evaluate((url) => sessionStorage.setItem('launch-url', url), reply.href);
	await page.reload();
	await deliver(page, reply.href);
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('code-trades'))).toBe('1');
});

test('Android refuses a compatibility app password issued in place of a device session', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('credential-kind', 'app_password'));
	await deliverApproval(page);
	await expect(page.getByRole('alert')).toContainText('Device session');
	await expect(page.getByRole('button', { name: 'Retry connection' })).toHaveCount(0);
	expect(
		await page.evaluate(() => sessionStorage.getItem('capacitor-storage_dn.mobile.session'))
	).toBeNull();
});

test('Android media notification opens the paused player on cold and warm taps', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	await page.evaluate(() => {
		sessionStorage.setItem('restored-song', 'Night service');
		sessionStorage.setItem('media-tap', '1');
	});
	await page.reload();
	const active = page.getByRole('region', { name: 'Now playing', exact: true });
	await expect(active).toBeVisible();
	await minimizePlayer(page);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.evaluate(() => window.dispatchEvent(new Event('dn-player-notification')));
	await expect(page.getByRole('heading', { name: 'Settings', exact: true })).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem('media-tap', '1');
		window.dispatchEvent(new Event('dn-player-notification'));
	});
	await expect(active).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('toggled-playback'))).toBeNull();
});

test('a download notification waits for browser sign-in and opens Offline music only once per tap', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await page.goto('/');
	await page.evaluate(() => sessionStorage.setItem('notification-tap', '1'));
	await expect(page.getByLabel('Server address')).toBeVisible();
	await page.evaluate(() => window.dispatchEvent(new Event('dn-download-notification')));
	expect(await page.evaluate(() => sessionStorage.getItem('notification-tap'))).toBe('1');
	await deliverApproval(page);
	const heading = (name: string) => page.getByRole('heading', { name, exact: true });
	await expect(heading('Offline music')).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('notification-opens'))).toBe('1');

	// A cold notification overrides this listener's saved Now Playing screen for this launch.
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name: 'Navigation bar and start screen', exact: true }).click();
	await chooseOption(page.getByLabel('Start screen'), 'player');
	await page.evaluate(() => {
		sessionStorage.setItem('restored-song', 'Night service');
		sessionStorage.setItem('notification-tap', '1');
	});
	await page.reload();
	await expect(heading('Offline music')).toBeVisible();
	await page.reload();
	await expect(page.getByRole('region', { name: 'Now playing' })).toBeVisible();

	// A warm tap leaves the restored song paused and takes the listener out of Settings.
	await minimizePlayer(page);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await expect(heading('Settings')).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem('notification-tap', '1');
		window.dispatchEvent(new Event('dn-download-notification'));
	});
	await expect(heading('Offline music')).toBeVisible();
	await expect(heading('Settings')).toHaveCount(0);
	expect(await page.evaluate(() => sessionStorage.getItem('notification-opens'))).toBe('3');
	expect(await page.evaluate(() => sessionStorage.getItem('toggled-playback'))).toBeNull();
	await page.getByRole('button', { name: 'Home', exact: true }).click();
	await page.evaluate(() => window.dispatchEvent(new Event('dn-download-notification')));
	await expect(heading('Home')).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('notification-opens'))).toBe('3');
});

test('pinning a playlist opens its detail on cold and warm Android launcher taps', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	await button('Library').click();
	await button('Browse Playlists').click();
	await button('More options for Night drive').click();
	await button('Add Android launcher shortcut').click();
	await expect(page.getByText('Confirm the playlist shortcut in your launcher.')).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('pinned'))).toBe('playlist:night');
	await page.evaluate(() => sessionStorage.setItem('shortcut-launch', 'playlist:night'));
	await page.reload();
	await expect(page.getByRole('heading', { name: 'Night drive' })).toBeVisible();
	await button('Home').click();
	await page.evaluate(() => {
		sessionStorage.setItem('shortcut-launch', 'playlist:night');
		window.dispatchEvent(new Event('dn-playlist-shortcut'));
	});
	await expect(page.getByRole('heading', { name: 'Night drive' })).toBeVisible();
});

test('the chosen start screen works offline and opens a restored song without starting playback', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	const heading = (name: string) => page.getByRole('heading', { name, exact: true });
	const openInterface = async () => {
		await page.getByRole('button', { name: 'Settings', exact: true }).click();
		await page
			.getByRole('button', { name: 'Navigation bar and start screen', exact: true })
			.click();
	};
	await expect(heading('Home')).toBeVisible();
	await openInterface();
	const start = page.getByLabel('Start screen');
	await expect(start).toHaveAttribute('data-value', 'automatic');
	await chooseOption(start, 'player');
	await page.reload();
	await expect(heading('Library')).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem('restored-song', 'Night service');
		sessionStorage.setItem('offline-only', '1');
	});
	await page.reload();
	const player = page.getByRole('region', { name: 'Now playing' });
	await expect(player).toBeVisible();
	await expect(player.getByText('Night service', { exact: true }).first()).toBeVisible();
	await expect(player.getByRole('button', { name: 'Play', exact: true })).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('toggled-playback'))).toBeNull();
	await minimizePlayer(page);
	await expect(heading('Library')).toBeVisible();
	await openInterface();
	await chooseOption(start, 'library');
	await page.reload();
	await expect(heading('Library')).toBeVisible();
	await openInterface();
	await chooseOption(start, 'home');
	await page.reload();
	await expect(heading('Home')).toBeVisible();
	await openInterface();
	await page.getByRole('button', { name: 'Restore navigation defaults' }).click();
	await page.reload();
	await expect(heading('Offline music')).toBeVisible();
});

test('download notification settings open on demand and reflect Android changes on return', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name: 'Download preferences', exact: true }).click();
	const group = page.getByRole('group', { name: 'Download notifications' });
	await expect(group.getByRole('status')).toHaveText('Off for OtoHari.');
	expect(
		await page.evaluate(() => sessionStorage.getItem('opened-notification-settings'))
	).toBeNull();
	await group.getByRole('button', { name: 'Open Android notification settings' }).click();
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('opened-notification-settings')))
		.toBe('1');
	for (const [state, text] of [
		['appOn', 'On for OtoHari. The download channel appears after your first download starts.'],
		['channelOff', 'Off for offline downloads.'],
		['on', 'On for offline downloads.']
	]) {
		await page.evaluate((value) => {
			sessionStorage.setItem('notification-state', value);
			window.dispatchEvent(new Event('fixture-system-resume'));
		}, state);
		await expect(group.getByRole('status')).toHaveText(text);
	}
});

test('Android offline history settings preserve pending listens until discard is confirmed', async ({
	page
}) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name: 'Offline listening history', exact: true }).click();
	const history = page.getByRole('group', { name: 'Offline listening history' }),
		enabled = history.getByLabel('Record offline listens');
	await expect(enabled).toBeChecked();
	await expect(history.getByText('2 listens waiting to sync.')).toBeVisible();
	await enabled.uncheck();
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('history-enabled')))
		.toBe('false');
	await history.getByRole('button', { name: 'Discard pending listens' }).click();
	await history.getByRole('button', { name: 'Cancel' }).click();
	await expect(history.getByText('2 listens waiting to sync.')).toBeVisible();
	await history.getByRole('button', { name: 'Discard pending listens' }).click();
	await history.getByRole('button', { name: 'Confirm discard' }).click();
	await expect(history.getByText('Pending listens discarded.')).toBeVisible();
	await expect(history.getByRole('button', { name: 'Discard pending listens' })).toHaveCount(0);
	await enabled.check();
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('history-enabled')))
		.toBe('true');
});

test('queued Android downloads survive navigation and expose waiting, retry and cancel in Offline music', async ({
	page
}) => {
	await page.setViewportSize({ width: 320, height: 760 });
	await page.addInitScript(() => {
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('restored-song', 'Night service');
		sessionStorage.setItem('offline-only', '1');
	});
	await deliverApproval(page);
	const button = (name: string) => page.getByRole('button', { name, exact: true });
	const queue = page.getByRole('region', { name: 'Download queue' });
	await expect(page.getByRole('heading', { name: 'Offline music', exact: true })).toBeVisible();
	await expect(queue).toHaveCount(0);
	await button('Open player for Night service').click();
	await page.getByRole('button', { name: 'More actions', exact: true }).click();
	await page.getByText('Library actions', { exact: true }).click();
	await button('Queue for download').click();
	await expect(
		page.getByRole('status').filter({ hasText: '1 song queued for download.' })
	).toBeVisible();
	await button('Queue for download').click();
	await expect(
		page.getByRole('status').filter({ hasText: '1 song already in the download queue.' })
	).toBeVisible();
	await button('View download queue').click();
	await expect(queue.getByRole('status')).toContainText('Waiting for offline-only playback');
	await page.reload();
	await expect(queue.getByRole('status')).toContainText('0 of 1 saved');
	await page.evaluate(() => {
		sessionStorage.setItem(
			'download-queue',
			JSON.stringify({
				state: 'downloading',
				total: 1,
				pending: 1,
				failed: 0,
				saved: 0,
				lastError: '',
				current: { id: 'saved', title: 'Night service', artist: 'Strings' }
			})
		);
		window.dispatchEvent(new Event('fixture-download-update'));
	});
	await expect(queue.getByText('Night service · Strings', { exact: true })).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem(
			'download-queue',
			JSON.stringify({
				state: 'failed',
				total: 1,
				pending: 0,
				failed: 1,
				saved: 0,
				lastError: 'File unavailable on DN.',
				failures: [
					{
						id: 'saved',
						title: 'Night service',
						artist: 'Strings',
						reason: 'File unavailable on DN.'
					}
				]
			})
		);
		window.dispatchEvent(new Event('fixture-download-update'));
	});
	await expect(
		queue.getByRole('list', { name: 'Failed songs' }).getByText('File unavailable on DN.')
	).toBeVisible();
	await button('Retry failed downloads').click();
	await expect(queue.getByRole('status')).toContainText('Queued for download');
	await button('Cancel remaining downloads').click();
	await expect(queue).toHaveCount(0);
	await page.evaluate(() => {
		sessionStorage.setItem(
			'download-queue',
			JSON.stringify({
				state: 'complete',
				total: 1,
				pending: 0,
				failed: 0,
				saved: 1,
				lastError: ''
			})
		);
		window.dispatchEvent(new Event('fixture-download-update'));
	});
	await expect(queue.getByRole('status')).toContainText('Downloads complete · 1 of 1 saved');
	await button('Dismiss download summary').click();
	await expect(queue).toHaveCount(0);
	await button('Settings').click();
	await button('Sign out').click();
	await expect(page.getByLabel('Server address')).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('cancel-downloads'))).toBe('3');
});

test('an Android listener refreshes, hides and selects speakers in one output list', async ({
	page
}) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('restored-song', 'Night service');
		localStorage.setItem('dn.mobile.interface.v2', JSON.stringify({ surface: 'glass' }));
	});
	await deliverApproval(page);
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	const menu = page.getByRole('heading', { name: 'Settings', exact: true });
	const output = page.getByRole('button', { name: 'Cast and audio output', exact: true });
	expect((await output.boundingBox())!.height).toBeGreaterThanOrEqual(44);
	await output.click();
	const sheet = page.getByRole('dialog', { name: 'Play on' });
	const local = sheet.getByRole('button', { name: /^This device/i });
	const receiver = sheet.getByRole('button', { name: /^Fixture receiver/i });
	const chromecast = sheet.getByRole('button', { name: /^Fixture Chromecast/i });
	const refresh = sheet.getByRole('button', { name: 'Refresh speakers' });
	const hidden = sheet.getByText(/Hidden speakers/i);
	const advanced = sheet.getByRole('button', { name: 'More output options' });
	const chooser = sheet.getByRole('button', { name: 'Choose Google Cast device' });
	const settings = sheet.getByRole('button', { name: 'Open Cast settings' });
	await expect(chooser).toHaveCount(0);
	await page.setViewportSize({ width: 320, height: 720 });
	await advanced.click();
	await expect(advanced).toHaveAttribute('aria-expanded', 'true');
	await expect(chooser).toBeEnabled();
	const chooserBox = (await chooser.boundingBox())!;
	const settingsBox = (await settings.boundingBox())!;
	expect(chooserBox.height).toBeGreaterThanOrEqual(48);
	expect(settingsBox.height).toBeGreaterThanOrEqual(48);
	expect(settingsBox.y).toBeGreaterThanOrEqual(chooserBox.y + chooserBox.height - 1);
	expect(settingsBox.x).toEqual(chooserBox.x);
	expect(settingsBox.x + settingsBox.width).toBeLessThanOrEqual(320);
	await advanced.click();
	await expect(settings).toHaveCount(0);
	await expect(local).toHaveAttribute('aria-pressed', 'true');
	await expect(receiver).toBeVisible();
	await expect(chromecast).toBeVisible();
	await sheet.getByRole('button', { name: 'Hide Fixture receiver' }).click();
	await expect(receiver).toHaveCount(0);
	await refresh.click();
	await expect
		.poll(() =>
			page.evaluate(() => [
				sessionStorage.getItem('findOutputs'),
				sessionStorage.getItem('findCastOutputs')
			])
		)
		.toEqual(['2', '2']);
	await expect(receiver).toHaveCount(0);
	await expect(chromecast).toBeVisible();
	await page.reload();
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await output.click();
	await expect(chromecast).toBeVisible();
	await expect(receiver).toHaveCount(0);
	await hidden.click();
	await sheet.getByRole('button', { name: 'Show Fixture receiver' }).click();
	await receiver.click();
	await expect(receiver).toHaveAttribute('aria-pressed', 'true');
	await local.click();
	await expect(local).toHaveAttribute('aria-pressed', 'true');
	await chromecast.click();
	await expect(chromecast).toHaveAttribute('aria-pressed', 'true');
	await page.keyboard.press('Escape');
	await expect(menu).toBeVisible();
	await output.click();
	await expect(chromecast).toHaveAttribute('aria-pressed', 'true');
	await local.click();
	await expect(local).toHaveAttribute('aria-pressed', 'true');
	const androidBack = () =>
		page.evaluate(() => (window as unknown as { pressAndroidBack(): void }).pressAndroidBack());
	await androidBack();
	await expect(sheet).toHaveCount(0);
	await expect(output).toBeFocused();
	await androidBack();
	await expect(menu).toHaveCount(0);
	await expect(page.getByRole('button', { name: 'Settings', exact: true })).toBeFocused();
	await page.getByRole('button', { name: 'Open player for Night service' }).click();
	await expect(output).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
	await expect(output).toHaveCSS('background-image', 'none');
	await expect(output).toHaveCSS('box-shadow', 'none');
	await page.keyboard.press('Tab');
	await output.focus();
	await expect(output).toHaveCSS('outline-width', '3px');
	await output.click();
	await expect(output).toHaveAttribute('aria-expanded', 'true');
	await expect(local).toHaveAttribute('aria-pressed', 'true');
	await expect(refresh).toBeVisible();
});

test('Android can finish a returned browser sign-in after the network and app restart', async ({
	page
}) => {
	const launched = await deliverApproval(page);
	await expect(page.getByRole('alert')).toContainText('Server unreachable.');
	await page.evaluate(() => sessionStorage.setItem('reconnected', '1'));
	await page.reload();
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('browser-url'))).toBe(launched);
	expect(await page.evaluate(() => sessionStorage.getItem('code-trades'))).toBe('1');
});

test('changing servers cancels profile verification already in flight', async ({ page }) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('hold-profile', '1');
		sessionStorage.setItem('reconnected', '1');
	});
	await deliverApproval(page);
	await page.getByRole('button', { name: 'Change server' }).click();
	await expect(page.getByLabel('Server address')).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('revoked-device'))).toBe('1');
	await page.evaluate(async () => {
		window.dispatchEvent(new Event('release-profile'));
		// The fixture bridge settles the request and storage calls in microtasks.
		await new Promise((resolve) => requestAnimationFrame(resolve));
	});
	await expect(page.getByLabel('Server address')).toBeVisible();
	await page.reload();
	await expect(page.getByLabel('Server address')).toBeVisible();
	expect(
		await page.evaluate(() => sessionStorage.getItem('capacitor-storage_dn.mobile.session'))
	).toBeNull();
});

test('the screen-on preference applies only on Now Playing and persists on the device', async ({
	page
}) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('restored-song', 'Night service');
	});
	await deliverApproval(page);
	const mini = page.getByRole('button', { name: 'Open player for Night service' });
	const player = page.getByRole('region', { name: 'Now playing', exact: true });
	const menu = page.getByRole('button', { name: 'More actions', exact: true });
	const keep = page.getByRole('switch', { name: 'Keep screen on' });
	const nativeFlag = () => page.evaluate(() => sessionStorage.getItem('test-screen-on'));

	await mini.click();
	await menu.click();
	await expect(keep).not.toBeChecked();
	expect(await nativeFlag()).toBeNull();
	await keep.check();
	await expect.poll(nativeFlag).toBe('true');

	await page.keyboard.press('Escape');
	await expect(keep).toBeHidden();
	await player.getByRole('button', { name: /play queue/i }).click();
	await expect(page.getByRole('heading', { name: 'Play queue' })).toBeVisible();
	await expect.poll(nativeFlag).toBe('false');
	await page.keyboard.press('Escape');
	await expect(player).toBeVisible();
	await expect.poll(nativeFlag).toBe('true');

	await minimizePlayer(page);
	await expect.poll(nativeFlag).toBe('false');
	await page.reload();
	await expect(mini).toBeVisible();
	expect(await nativeFlag()).toBe('false');
	await mini.click();
	await expect.poll(nativeFlag).toBe('true');
	await menu.click();
	await expect(keep).toBeChecked();
	await keep.uncheck();
	await expect.poll(nativeFlag).toBe('false');
});

test('a sustained player swipe survives a native playback-state refresh', async ({ page }) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('restored-song', 'Night service');
		sessionStorage.setItem('offline-only', '1');
	});
	await deliverApproval(page);
	await page.getByRole('button', { name: 'Open player for Night service' }).click();
	const touch = await touchRange(page);
	try {
		const artwork = page.locator('[data-part=now-playing] .hero');
		const origin = await touch.point(artwork);
		await touch.hold(artwork);
		await touch.moveTo(origin.x, origin.y - 23);
		// This is the same refresh used by the foreground polling timer. The mock native bridge
		// supplies fresh track objects, just as Capacitor deserializes each Media3 snapshot.
		await page.evaluate(async () => {
			document.dispatchEvent(new Event('visibilitychange'));
			await new Promise<void>((done) =>
				requestAnimationFrame(() => requestAnimationFrame(() => done()))
			);
		});
		await touch.moveTo(origin.x, origin.y - 88);
		await touch.lift();
		await expect(page.getByRole('heading', { name: 'Play queue' })).toBeVisible();
	} finally {
		await touch.close();
	}
});

test.describe('iPhone integration', () => {
	test.use({ nativePlatform: 'ios' });
	test('iPhone exposes queue extension and native audio preferences', async ({ page }) => {
		await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
		await deliverApproval(page);
		await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
		const button = (name: string) => page.getByRole('button', { name, exact: true });
		await button('Settings').click();
		await expect(button('Player handoff')).toHaveCount(0);
		await button('Sound').click();
		await expect(page.getByRole('heading', { name: 'Frequency bands' })).toBeVisible();
		await button('Back').click();
		await button('Play queue').click();
		await page.getByRole('switch', { name: 'Autoplay when the queue ends' }).check();
		await expect
			.poll(() => page.evaluate(() => sessionStorage.getItem('iphone-autoplay')))
			.toBe('true');
		await button('Back').click();
		await button('Sound').click();
		await chooseOption(page.getByRole('combobox', { name: 'Volume normalization' }), 'album');
		await expect
			.poll(() => page.evaluate(() => sessionStorage.getItem('iphone-gain')))
			.toBe('album');
	});
	test('pinned collections sync together on an allowed network', async ({ page }) => {
		const pins = [
			{ kind: 'artist', id: 'artist-a', name: 'Dawn' },
			{ kind: 'recent', id: 'recent', name: 'Recent' }
		];
		await page.addInitScript((pins) => {
			sessionStorage.setItem('reconnected', '1');
			sessionStorage.setItem('fixture-pins', JSON.stringify(pins));
			sessionStorage.setItem('pin-network', 'blocked');
		}, pins);
		await deliverApproval(page);
		await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
		const button = (name: string) => page.getByRole('button', { name, exact: true });
		await button('Settings').click();
		await button('Download preferences').click();
		await expect(button('Stop keeping Dawn offline')).toBeVisible();
		await button('Keep a collection offline').click();
		const picker = page.getByRole('dialog', { name: 'Keep a collection offline' });
		await picker.getByRole('searchbox', { name: 'Search collections' }).fill('night');
		await picker.getByRole('button', { name: 'Night drive', exact: true }).click();
		await expect(picker.getByRole('button', { name: 'Save', exact: true })).toBeEnabled();
		await picker.getByRole('button', { name: 'Cancel', exact: true }).click();
		await expect(picker).toHaveCount(0);
		expect(await page.evaluate(() => sessionStorage.getItem('planned-members'))).toBeNull();
		await page.evaluate(() => sessionStorage.setItem('pin-network', 'allowed'));
		await button('Update automatic downloads').click();
		await expect
			.poll(() => page.evaluate(() => sessionStorage.getItem('saved-pin-song-b')))
			.toBe('yes');
		const members = await page.evaluate(() =>
			JSON.parse(sessionStorage.getItem('planned-members')!)
		);
		expect(members).toEqual([
			{ ...pins[0], ids: ['song-a', 'song-b'], complete: true },
			{ ...pins[1], ids: ['song-a'], complete: true }
		]);
	});
	test('a returned OIDC session survives a network failure and a stale launch URL', async ({
		page
	}) => {
		await deliverApproval(page);
		await expect(page.getByRole('alert')).toContainText('Server unreachable.');
		expect(await page.evaluate(() => sessionStorage.getItem('browser-closed'))).toBe('1');
		await page.evaluate(() => {
			sessionStorage.setItem(
				'launch-url',
				'app.droppedneedle.mobile://connect?error=access_denied&state=older'
			);
			sessionStorage.setItem('reconnected', '1');
		});
		await page.reload();
		await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
		expect(await page.evaluate(() => sessionStorage.getItem('code-trades'))).toBe('1');
	});
	test('a cancelled iPhone approval dismisses the browser and allows a new sign-in', async ({
		page
	}) => {
		const entry = await beginSignIn(page);
		expect(entry.searchParams.get('name')).toMatch(/^iPhone /);
		const response = new URL(entry.searchParams.get('redirect_uri')!);
		response.search = new URLSearchParams({
			error: 'access_denied',
			state: entry.searchParams.get('state')!
		}).toString();
		await deliver(page, response.href);
		await expect(page.getByRole('alert')).toContainText('cancelled');
		expect(await page.evaluate(() => sessionStorage.getItem('browser-closed'))).toBe('1');
		expect(await page.evaluate(() => sessionStorage.getItem('code-trades'))).toBeNull();
		await page.getByRole('button', { name: 'Continue in browser' }).click();
		await expect
			.poll(() => page.evaluate(() => sessionStorage.getItem('browser-url')))
			.not.toBe(entry.href);
	});
	test('the signed-in listener can open AirPlay and return to a pinned playlist', async ({
		page
	}) => {
		await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
		await deliverApproval(page, true);
		const button = (name: string) => page.getByRole('button', { name, exact: true });
		await button('Settings').click();
		await button('Cast and audio output').click();
		await expect
			.poll(() => page.evaluate(() => JSON.parse(sessionStorage.getItem('opened-airplay') ?? 'null')))
			.toEqual({
				current: 'Current output',
				choose: 'Choose AirPlay output',
				hint: 'Tap the AirPlay button below to see available speakers.'
			});
		await page
			.locator('nav.shortcuts')
			.getByRole('button', { name: 'Library', exact: true })
			.click();
		await button('Browse Playlists').click();
		await button('More options for Night drive').click();
		await button('Add Home Screen quick action').click();
		await expect(
			page.getByText('Touch and hold OtoHari on the Home Screen to open this playlist.')
		).toBeVisible();
		await page.evaluate(() => sessionStorage.setItem('shortcut-launch', 'playlist:night'));
		await page.reload();
		await expect(page.getByRole('heading', { name: 'Night drive' })).toBeVisible();
		await button('Home').click();
		await page.evaluate(() => {
			sessionStorage.setItem('shortcut-launch', 'playlist:night');
			window.dispatchEvent(new Event('dn-playlist-shortcut'));
		});
		await expect(page.getByRole('heading', { name: 'Night drive' })).toBeVisible();
		await button('Back to playlists').click();
		await button('More options for Night drive').click();
		await button('Remove Home Screen quick action').click();
		await expect(page.getByText('Home Screen quick action removed.')).toBeVisible();
		await button('More options for Night drive').click();
		await button('Add Home Screen quick action').click();
		await button('Settings').click();
		await button('Sign out').click();
		await expect(page.getByLabel('Server address')).toBeVisible();
		await expect.poll(() => page.evaluate(() => sessionStorage.getItem('pinned'))).toBeNull();
	});
});

test('an expired pairing revokes its unused device session', async ({ page }) => {
	await page.clock.install();
	await page.addInitScript(() => sessionStorage.setItem('proxy-denied', '1'));
	await deliverApproval(page);
	const retry = page.getByRole('button', { name: 'Retry connection' });
	await expect(retry).toBeVisible();
	expect(await page.evaluate(() => sessionStorage.getItem('revoked-device'))).toBeNull();
	await page.clock.fastForward(11 * 60_000);
	await retry.click();
	await expect.poll(() => page.evaluate(() => sessionStorage.getItem('revoked-device'))).toBe('1');
	await expect(retry).toBeHidden();
});

test('a proxy denial preserves the pairing reply for retry', async ({ page }) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('proxy-denied', '1');
		sessionStorage.setItem('reconnected', '1');
	});
	await deliverApproval(page);
	const retry = page.getByRole('button', { name: 'Retry connection' });
	await expect(retry).toBeVisible();
	await page.evaluate(() => sessionStorage.removeItem('proxy-denied'));
	await retry.click();
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
});

test('unconfirmed device sign-out survives restart and retries on reconnect', async ({ page }) => {
	await page.addInitScript(() => sessionStorage.setItem('reconnected', '1'));
	await deliverApproval(page);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.evaluate(() => sessionStorage.setItem('logout-unconfirmed', '1'));
	await page.getByRole('button', { name: 'Sign out', exact: true }).click();
	const link = page.getByRole('button', { name: 'Manage server sessions' });
	await expect(link).toBeVisible();
	await page.reload();
	await expect(page.getByLabel('Server address')).toBeVisible();
	await expect(link).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.removeItem('logout-unconfirmed');
		window.dispatchEvent(new Event('online'));
	});
	await expect.poll(() => page.evaluate(() => sessionStorage.getItem('revoked-device'))).toBe('1');
	await expect(link).toHaveCount(0);
});

test('slow native polls coalesce and compact updates keep the queue until its version changes', async ({
	page
}) => {
	await page.addInitScript(() => {
		sessionStorage.setItem('reconnected', '1');
		sessionStorage.setItem('restored-song', 'Night service');
	});
	await deliverApproval(page);
	await expect(page.getByRole('button', { name: 'Open player for Night service' })).toBeVisible();
	// Drive the same foreground refresh as the timer, holding the first native read
	// open across several ticks and changing metadata on a later native queue edit.
	await page.clock.install();
	await page.evaluate(() => {
		type Bridge = {
			nativePromise: (
				plugin: string,
				method: string,
				opts?: { knownQueue?: string }
			) => Promise<unknown>;
		};
		const bridge = (window as unknown as { Capacitor: Bridge }).Capacitor;
		const original = bridge.nativePromise.bind(bridge);
		let reads = 0;
		bridge.nativePromise = async (plugin, method, opts) => {
			if (plugin !== 'DNPlayer' || method !== 'getState') return original(plugin, method, opts);
			reads++;
			sessionStorage.setItem('poll-reads', String(reads));
			const queueVersion = sessionStorage.getItem('poll-version') ?? 'first';
			const snapshot = {
				queueVersion,
				playing: false,
				index: 0,
				position: 37,
				duration: 120,
				repeat: 'off',
				error: null
			};
			if (reads === 1 || queueVersion === 'superseded') {
				sessionStorage.setItem('waiting-poll', queueVersion);
				await new Promise<void>((done) =>
					window.addEventListener('release-poll', () => done(), { once: true })
				);
			}
			if (opts?.knownQueue === queueVersion) {
				sessionStorage.setItem('compact-poll', queueVersion);
				return { ...snapshot, playing: true };
			}
			return {
				...snapshot,
				tracks: Array.from({ length: 2000 }, (_, i) => ({
					id: String(i),
					title: queueVersion + ' recording ' + i,
					artist: 'Artist',
					album: 'Album',
					streamUrl: '/api/v3/stream/local/' + i
				}))
			};
		};
		for (let n = 0; n < 4; n++) document.dispatchEvent(new Event('visibilitychange'));
	});
	expect(await page.evaluate(() => sessionStorage.getItem('poll-reads'))).toBe('1');
	await page.evaluate(() => window.dispatchEvent(new Event('release-poll')));
	await expect(
		page.getByRole('button', { name: 'Open player for first recording 0' })
	).toBeVisible();
	await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('compact-poll')))
		.toBe('first');
	await expect(
		page.getByRole('button', { name: 'Open player for first recording 0' })
	).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem('poll-version', 'edited');
		document.dispatchEvent(new Event('visibilitychange'));
	});
	await expect(
		page.getByRole('button', { name: 'Open player for edited recording 0' })
	).toBeVisible();
	await page.evaluate(() => {
		sessionStorage.setItem('poll-version', 'superseded');
		document.dispatchEvent(new Event('visibilitychange'));
	});
	await expect
		.poll(() => page.evaluate(() => sessionStorage.getItem('waiting-poll')))
		.toBe('superseded');
	await page.getByRole('button', { name: 'Play', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Open player for Night service' })).toBeVisible();
	await page.evaluate(async () => {
		window.dispatchEvent(new Event('release-poll'));
		await new Promise<void>((done) => requestAnimationFrame(() => done()));
	});
	await expect(page.getByRole('button', { name: 'Open player for Night service' })).toBeVisible();
});

test.describe('iPhone Share Sheet', () => {
	test.use({ nativePlatform: 'ios' });
	test('a native shared song opens Search after sign-in and again when the app is already open', async ({
		page
	}) => {
		await page.addInitScript(() => {
			sessionStorage.setItem('reconnected', '1');
			sessionStorage.setItem('shared-song', 'https://youtu.be/abcdefghijk?si=tracking');
		});
		await deliverApproval(page);
		const input = page.getByRole('searchbox', { name: 'Search music' });
		await expect(input).toHaveValue('https://youtu.be/abcdefghijk');
		await expect(
			page.getByText('No MusicBrainz recording matches this link.', { exact: false })
		).toBeVisible();
		await page.getByRole('navigation').getByRole('button', { name: 'Home', exact: true }).click();
		await page.evaluate(() => {
			sessionStorage.setItem('shared-song', 'https://music.apple.com/jp/song/sample/12');
			window.dispatchEvent(new Event('dn-shared-song'));
		});
		await expect(input).toHaveValue('https://music.apple.com/jp/song/sample/12');
		await page.getByRole('navigation').getByRole('button', { name: 'Home', exact: true }).click();
		await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
		await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	});
});

test.describe('iPhone song transitions', () => {
	test.use({ nativePlatform: 'ios' });
	test('now playing edits independent fades for this song and restores playback defaults', async ({
		page
	}) => {
		await page.addInitScript(() => {
			sessionStorage.setItem('reconnected', '1');
			sessionStorage.setItem('restored-song', 'Night service');
		});
		await deliverApproval(page);
		await page.getByRole('button', { name: 'Open player for Night service' }).click();
		await page.getByRole('button', { name: 'More actions', exact: true }).click();
		await page.getByText('Playback options', { exact: true }).click();
		await page.getByText('Fades for this song', { exact: true }).click();
		const mode = page.getByRole('combobox', { name: 'Transition', exact: true });
		await chooseOption(mode, 'custom');
		await chooseOption(page.getByRole('combobox', { name: 'Fade out', exact: true }), '2000');
		await expect
			.poll(() =>
				page.evaluate(
					() => JSON.parse(sessionStorage.getItem('song-fade-rule') ?? 'null')?.fadeOutMs
				)
			)
			.toBe(2000);
		await chooseOption(mode, 'off');
		await expect(page.getByRole('combobox', { name: 'Fade out', exact: true })).toHaveCount(0);
		await chooseOption(mode, 'inherit');
		await expect
			.poll(() =>
				page.evaluate(() => JSON.parse(sessionStorage.getItem('song-fade-rule') ?? 'null')?.mode)
			)
			.toBe('inherit');
	});
});
