import { expect, test } from '@playwright/test';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { chooseOption } from './fixtures/inlineChoice';

const platform = 'android';
test('a listener combines a local music preset with their output profile on stock DN', async ({
	page
}) => {
	await page.addInitScript((platform) => {
		const methods: Record<string, string[]> = {
			App: ['getLaunchUrl', 'addListener', 'removeListener'],
			Browser: ['open'],
			SecureStorage: ['internalGetItem', 'internalRemoveItem', 'internalSetItem'],
			DNRead: ['read', 'cancel'],
			DNOffline: [
				'options',
				'snapshot',
				'addListener',
				'removeListener',
				'historySettings',
				'cancelAutomatic'
			],
			DNPlayer: [
				'getState',
				'restore',
				'addListener',
				'removeListener',
				'clearSession',
				'soundSettings',
				'getEqualizer',
				'setMusicEqualizer',
				'setEqualizer',
				'setEqualizerOutput'
			]
		};
		Object.assign(
			window,
			platform === 'android'
				? { androidBridge: {} }
				: { webkit: { messageHandlers: { bridge: {} } } }
		);
		Object.assign(window, {
			Capacitor: {
				PluginHeaders: Object.entries(methods).map(([name, values]) => ({
					name,
					methods: values.map((name) => ({
						name,
						rtype: name === 'addListener' ? 'callback' : 'promise'
					}))
				})),
				nativeCallback: () => 0,
				nativePromise: async (
					plugin: string,
					method: string,
					opts: Record<string, unknown> = {}
				) => {
					if (plugin === 'DNRead') {
							if (method === 'cancel') return {};
							const headers = new Headers();
							if (typeof opts.token === 'string' && opts.token) headers.set('Authorization', 'Bearer ' + opts.token);
							if (typeof opts.contentType === 'string') headers.set('Content-Type', opts.contentType);
							const response = await fetch(String(opts.url), {
								method: String(opts.method ?? 'GET'),
								headers,
								body: typeof opts.body === 'string' ? opts.body : undefined
							});
							const data = await response.text();
							return {
								status: response.status,
								type: (response.headers.get('Content-Type') ?? '').split(';')[0],
								data
							};
					}
					if (plugin === 'SecureStorage') {
						const key = 'fixture.secure.' + opts.prefixedKey;
						if (method === 'internalSetItem') sessionStorage.setItem(key, String(opts.data));
						if (method === 'internalRemoveItem') sessionStorage.removeItem(key);
						return { data: sessionStorage.getItem(key), success: true };
					}
					if (plugin === 'DNOffline')
						return method === 'snapshot'
							? { items: [], options: { offlineOnly: false } }
							: { offlineOnly: false };
					if (plugin === 'DNPlayer') {
						if (method === 'setMusicEqualizer') {
							sessionStorage.setItem('music-write', JSON.stringify(opts));
						}
						if (method === 'getEqualizer' || method === 'setMusicEqualizer') {
							const choice = JSON.parse(sessionStorage.getItem('music-write') ?? '{}');
							return {
								available: true,
								enabled: true,
								preset: 'Custom',
								centers: [31000, 16000000],
								levels: [300, -200],
								minimum: -1200,
								maximum: 1200,
								output: { id: 'headphones', name: 'Headphones', assigned: true },
								music: { owner: 'fixture-owner', preset: choice.preset ?? '' }
							};
						}
						if (method === 'setEqualizer' || method === 'setEqualizerOutput')
							throw new Error('Output EQ was overwritten.');
						if (method === 'soundSettings') return { speed: 1, replayGain: 'off' };
						return {
							tracks: [],
							index: 0,
							position: 0,
							duration: 60,
							repeat: 'off',
							playing: false,
							error: null
						};
					}
					return {};
				}
			}
		});
	}, platform);
	const server = 'https://stock-eq.example';
	const proposed: string[] = [];
	await page.route(server + '/api/v3/**', async (route) => {
		const path = new URL(route.request().url()).pathname.split('/api/v3/')[1];
		if (path === 'auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
		if (path === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
		if (path === 'me')
			return route.fulfill({ json: { id: 'listener', role: 'user', display_name: 'Listener' } });
		if (path.includes('equalizer')) proposed.push(path);
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: {} });
	});
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name: 'Sound', exact: true }).click();
	const music = page.getByRole('combobox', { name: 'Music preset' });
	await chooseOption(music, 'Bass Boost');
	await expect
		.poll(() => page.evaluate(() => JSON.parse(sessionStorage.getItem('music-write') ?? 'null')))
		.toEqual({
			owner: 'fixture-owner',
			preset: 'Bass Boost',
			levels: [800, 600, 400, 200, 0, 0, 0, 0, 0, 0]
		});
	await expect(page.getByRole('slider', { name: '31 Hz', exact: true })).toHaveValue('3');
	await chooseOption(music, '');
	await expect
		.poll(() =>
			page.evaluate(() => JSON.parse(sessionStorage.getItem('music-write') ?? 'null')?.preset)
		)
		.toBe('');
	expect(proposed).toEqual([]);
});
