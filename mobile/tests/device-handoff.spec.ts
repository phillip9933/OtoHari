import { test, expect } from '@playwright/test';
import { resolve } from 'node:path';
import type { components } from '../../frontend/src/lib/api/v3/openapi';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { silentWav } from './fixtures/silentWav';

test('an opted-in phone accepts a paused queue then sends its live position to a peer', async ({
	page
}) => {
	test.fixme(true, 'Player handoff stays hidden until the protocol ships in upstream DN.');
	type Schema = components['schemas'];
	const server = 'https://library.example/dn',
		remote = crypto.randomUUID(),
		invalid = crypto.randomUUID(),
		receive = crypto.randomUUID();
	const tracks = ['one', 'two', 'one'].map((id, i) => ({
		id,
		title: 'Track ' + i,
		artist: 'Artist',
		album: 'Album'
	}));
	let command: Schema['DeviceCommand'] | undefined = {
		id: invalid,
		action: 'transfer',
		queue: { tracks, index: tracks.length, position_ms: 0, playing: false }
	};
	let rejected: string | null | undefined, sent: Schema['TransferQueue'] | undefined;
	let phone = '',
		starts = 0,
		importing = false;
	await page.route(server + '/api/v3/**', async (route) => {
		const request = route.request(),
			path = new URL(request.url()).pathname.replace('/dn/api/v3', '');
		const json = (value: unknown) => route.fulfill({ json: value });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'phone-session' });
		expect(request.headers().authorization).toBe('Bearer phone-session');
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener', role: 'user' });
		if (path.startsWith('/stream/local/'))
			return route.fulfill({ body: silentWav(60), contentType: 'audio/wav' });
		if (path === '/playback/devices/control') {
			const action = request.postDataJSON() as Schema['DeviceControlRequest'];
			if (action.target === remote) {
				expect(action.destination).toBe(phone);
				command = {
					id: receive,
					action: 'transfer',
					queue: { tracks, index: 2, position_ms: 14500, playing: false }
				};
				importing = true;
			} else {
				expect(action.target).toBe(phone);
				expect(action.destination).toBe(remote);
				command = { id: action.id, action: 'transfer' };
			}
			return route.fulfill({ status: 204 });
		}
		if (path === '/playback/devices/sync') {
			const hb = request.postDataJSON() as Schema['DeviceHeartbeat'];
			starts++;
			phone = hb.id;
			if (hb.receipt) {
				if (hb.receipt.id === invalid) rejected = hb.receipt.error;
				else expect(hb.receipt.error).toBeFalsy();
				if (hb.receipt.queue) sent = hb.receipt.queue;
				command = undefined;
			}
			const devices = [
				{ ...hb, busy: false },
				{
					id: remote,
					name: 'Desktop',
					title: 'Track 2',
					playing: false,
					can_transfer: true,
					busy: false
				}
			];
			return json({ devices, command });
		}
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected DN operation ' + path);
	});
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await page.getByRole('button', { name: 'Player handoff', exact: true }).click();
	expect(starts).toBe(0);
	await page.getByRole('checkbox', { name: /Allow other signed-in/ }).check();
	await expect.poll(() => rejected).toBe('The incoming playback queue is invalid or too large.');
	await expect(page.getByLabel('Playing on this device')).toHaveCount(0);
	await page.getByRole('button', { name: 'Continue here' }).click();
	await expect.poll(() => importing).toBe(true);
	await expect(page.getByLabel('Playing on this device')).toHaveText(
		'This player · Track 2 · Paused'
	);
	await page.getByRole('button', { name: 'Move queue there' }).click();
	await expect.poll(() => sent?.index).toBe(2);
	expect(sent?.tracks.map((t) => t.id)).toEqual(['one', 'two', 'one']);
	expect(sent?.position_ms).toBeCloseTo(14500, -1);
	expect(sent?.playing).toBe(false);
	expect(JSON.stringify(sent)).not.toMatch(/phone-session|https:|streamUrl/);
});

test('a previously opted-in phone hides handoff and makes no device-control requests', async ({
	page
}) => {
	const server = 'https://library.example/dn';
	const requests: string[] = [];
	await page.addInitScript(
		(url) =>
			localStorage.setItem(
				'dn.device-control.v1.' + JSON.stringify([url, 'listener']),
				JSON.stringify({ enabled: true, name: 'Fixture phone' })
			),
		server
	);
	await page.route(server + '/api/v3/**', async (route) => {
		const path = new URL(route.request().url()).pathname.replace('/dn/api/v3', '');
		const json = (value: unknown) => route.fulfill({ json: value });
		if (path === '/auth/providers') return json({ local: true, oidc: false });
		if (path === '/auth/login') return json({ token: 'phone-session' });
		if (path === '/me') return json({ id: 'listener', display_name: 'Listener', role: 'user' });
		if (path.startsWith('/playback/devices/')) {
			requests.push(path);
			return route.fulfill({ status: 404 });
		}
		if (await emptyBoardRead(route)) return;
		throw Error('Unexpected DN operation ' + path);
	});
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Settings', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Player handoff' })).toHaveCount(0);
	await page.getByRole('searchbox', { name: 'Search settings' }).fill('handoff');
	await expect(page.getByText('No matching settings.')).toBeVisible();
	expect(requests).toEqual([]);
});

test('handoff sleeps in hidden tabs and storage failures cannot leave a live connection', async ({
	page
}) => {
	const { build } = await import('vite');
	const built = await build({
		configFile: false,
		logLevel: 'silent',
		resolve: { dedupe: ['svelte'] },
		build: {
			write: false,
			lib: {
				entry: resolve('../frontend/src/lib/features/player/playback/deviceLink.ts'),
				formats: ['es'],
				fileName: 'handoff'
			}
		}
	});
	const bundle = Array.isArray(built) ? built[0] : built;
	if (!('output' in bundle) || bundle.output[0].type !== 'chunk') throw Error('Missing handoff fixture.');
	const body = bundle.output[0].code;
	await page.route('**/handoff.js', (route) => route.fulfill({ contentType: 'application/javascript', body }));
	await page.goto('/');
	const result = await page.evaluate(async () => {
		const url = '/handoff.js';
		const { connectDeviceLink, deviceLink }: typeof import('../../frontend/src/lib/features/player/playback/deviceLink') = await import(url);
		let hidden = true;
		Object.defineProperty(document, 'hidden', { get: () => hidden });
		const updates: string[] = [];
		let enabled = false;
		const unsubscribe = deviceLink.subscribe((state) => (enabled = state.enabled));
		const disconnect = connectDeviceLink({
			name: 'Test',
			scope: 'test',
			status: () => ({ playing: false, can_transfer: false }),
			heartbeat: async (body) => {
				updates.push(body.disconnect ? 'disconnect' : 'poll');
				return { devices: [] };
			},
			capture: () => { throw Error('No queue'); },
			restore: async () => {},
			playing: async () => {},
			skip: async () => {},
			command: async () => {}
		});
		const write = Storage.prototype.setItem;
		const fail = () => { throw new DOMException('Full', 'QuotaExceededError'); };
		Storage.prototype.setItem = fail;
		deviceLink.setEnabled(true);
		const failedEnable = enabled;
		Storage.prototype.setItem = write;
		deviceLink.setEnabled(true);
		deviceLink.refresh();
		await Promise.resolve();
		const background = updates.length;
		hidden = false;
		document.dispatchEvent(new Event('visibilitychange'));
		await Promise.resolve();
		Storage.prototype.setItem = fail;
		deviceLink.setEnabled(false);
		Storage.prototype.setItem = write;
		deviceLink.refresh();
		const disabled = !enabled;
		disconnect();
		unsubscribe();
		return { failedEnable, background, updates, disabled };
	});
	expect(result).toEqual({
		failedEnable: false,
		background: 0,
		updates: ['poll', 'disconnect'],
		disabled: true
	});
});
