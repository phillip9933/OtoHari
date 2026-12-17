import { expect, test, type Page } from '@playwright/test';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { localSignIn } from './fixtures/localSignIn';
import { silentWav } from './fixtures/silentWav';

async function mockIphone(page: Page) {
	await page.addInitScript(() => {
		const methods = {
			App: ['addListener'],
			Browser: ['open'],
			SecureStorage: ['internalGetItem', 'internalSetItem', 'internalRemoveItem'],
			CapacitorHttp: ['request', 'get'],
			DNRead: ['read', 'cancel'],
			DNOffline: ['options', 'snapshot', 'historySettings', 'addListener', 'removeListener'],
			DNPlayer: [
				'getState',
				'command',
				'discardSmartQueue',
				'restore',
				'storeSmartPage',
				'setSession',
				'clearSession',
				'setQueue',
				'addListener'
			]
		};
		const values = new Map<string, string>();
		const staged = new Map<string, string[]>();
		const audit = { current: '', pages: 0, max: 0, shuffled: false };
		let state: Record<string, unknown> = {
			tracks: [],
			index: -1,
			repeat: 'off',
			position: 0,
			duration: 0,
			playing: false,
			error: null
		};
		Object.assign(window, {
			webkit: { messageHandlers: { bridge: {} } },
			smartAudit: audit,
			Capacitor: {
				PluginHeaders: Object.entries(methods).map(([name, keys]) => ({
					name,
					methods: keys.map((name) => ({
						name,
						rtype: name === 'addListener' ? 'callback' : 'promise'
					}))
				})),
				nativeCallback: () => 0,
				nativePromise: async (plugin: string, method: string, o: Record<string, unknown> = {}) => {
					if (plugin === 'SecureStorage') {
						const k = String(o.prefixedKey);
						if (method === 'internalSetItem') values.set(k, String(o.data));
						if (method === 'internalRemoveItem') values.delete(k);
						return { success: true, data: values.get(k) ?? null };
					}
					if (plugin === 'DNRead' || plugin === 'CapacitorHttp') {
						if (method === 'cancel') return {};
						const headers = new Headers(o.headers as HeadersInit | undefined);
						if (typeof o.token === 'string' && o.token)
							headers.set('Authorization', 'Bearer ' + o.token);
						const response = await fetch(String(o.url), {
							method: plugin === 'DNRead' ? String(o.method ?? 'GET') : String(o.method),
							headers,
							body: plugin === 'DNRead' ? o.body as string | undefined : o.data === undefined ? undefined : JSON.stringify(o.data),
							redirect: 'error'
						});
						const data = await response.text();
						const type = (response.headers.get('Content-Type') ?? '').split(';')[0];
						return plugin === 'DNRead'
							? { status: response.status, type, data }
							: { status: response.status, headers: { 'content-type': type }, data: data ? JSON.parse(data) : undefined };
					}
					if (plugin === 'DNOffline')
						return method === 'snapshot'
							? { items: [], options: { offlineOnly: false } }
							: { offlineOnly: false };
					if (plugin !== 'DNPlayer') return {};
					if (method === 'storeSmartPage') {
						const tracks = o.tracks as { id: string }[],
							snapshot = String(o.snapshot),
							values = staged.get(snapshot) ?? [];
						if (values.length !== o.start || tracks.length > 100)
							throw Error('Invalid source page.');
						values.push(...tracks.map((t) => t.id));
						staged.set(snapshot, values);
						audit.pages++;
						audit.max = Math.max(audit.max, new TextEncoder().encode(JSON.stringify(o)).length);
					}
					if (method === 'setQueue') {
						const c = o.continuation as {
								loaded: number;
								total: number;
								smartSnapshot: string;
								smartOrder?: string;
							},
							list = staged.get(c.smartSnapshot);
						const tracks = o.tracks as { id: string }[],
							index = Number(o.index);
						if (!list || list.length !== c.total || tracks.length > 100)
							throw Error('Incomplete source.');
						const packed = c.smartOrder ? atob(c.smartOrder) : null;
						if (packed) {
							const ranks = Array.from(
								{ length: c.total },
								(_, i) => packed.charCodeAt(2 * i) * 256 + packed.charCodeAt(2 * i + 1)
							);
							if (
								packed.length !== c.total * 2 ||
								new Set(ranks).size !== c.total ||
								ranks.some((rank) => rank >= c.total)
							)
								throw Error('Incomplete shuffle permutation.');
						}
						audit.shuffled = !!packed;
						tracks.forEach((t, i) => {
							const n = c.loaded - tracks.length + i;
							const rank = packed
								? packed.charCodeAt(2 * n) * 256 + packed.charCodeAt(2 * n + 1)
								: n;
							if (list[rank] !== t.id) throw Error('Wrong playback occurrence.');
						});
						audit.current = tracks[index].id;
						state = {
							...state,
							tracks,
							index,
							playing: true,
							queueVersion: 'fixture',
							queueServer: o.serverUrl,
							queueUser: o.userId
						};
					}
					return state;
				}
			}
		});
	});
}
const readAudit = (page: Page) =>
	page.evaluate(
		() =>
			(
				window as unknown as {
					smartAudit: { current: string; pages: number; max: number; shuffled: boolean };
				}
			).smartAudit
	);

for (const platform of ['browser', 'iPhone bridge'] as const)
	test(
		'opens a 10,000-track smart playlist and plays a late match on ' + platform,
		async ({ page }) => {
			if (platform === 'iPhone bridge') await mockIphone(page);

			const server = 'https://smart-large.example/dn';
			const title = 'Large collection';
			const requested: number[] = [];
			const streams: string[] = [];
			let release!: () => void;
			const secondPage = new Promise<void>((resolve) => (release = resolve));
			await page.addInitScript(
				({ server, title }) => {
					const owner = JSON.stringify([server, 'listener']);
					const id = 'smart-many';
					localStorage.setItem(
						'dn.mobile.smart-playlists.v1.' + owner + '.' + id,
						JSON.stringify({
							id,
							name: title,
							genre: 'Rock',
							kind: 'songs',
							limit: 10000,
							sort: 'title',
							order: 'asc'
						})
					);
				},
				{ server, title }
			);
			await page.route(server + '/api/v3/**', async (route) => {
				const url = new URL(route.request().url());
				const path = url.pathname.split('/api/v3/')[1];
				if (path === 'auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
				if (path === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
				if (path === 'me')
					return route.fulfill({
						json: { id: 'listener', display_name: 'Listener', role: 'user' }
					});
				if (path === 'library/tracks' && url.searchParams.get('genre') === 'Rock') {
					const offset = Number(url.searchParams.get('after') || 0);
					if (offset && requested.length === 1) await secondPage;
					requested.push(offset);
					const total = 12000;
					const size = Math.min(Number(url.searchParams.get('limit')), total - offset);
					const items = Array.from({ length: size }, (_, i) => {
						const id = String(i + offset + 1).padStart(5, '0');
						return {
							id,
							title: 'Recording ' + id,
							genre: 'Rock',
							artist_name: 'Artist',
							album_title: 'Album',
							duration_seconds: 90,
							art_missing: true
						};
					});
					return route.fulfill({
						json: { items, total, next: offset + size < total ? String(offset + size) : null }
					});
				}
				if (path.startsWith('stream/local/')) {
					streams.push(path.split('/').pop()!);
					return route.fulfill({ body: silentWav(), contentType: 'audio/wav' });
				}
				if (await emptyBoardRead(route)) return;
				return route.fulfill({ status: 404 });
			});
			await localSignIn(page, server);
			await page.getByRole('button', { name: 'Library', exact: true }).click();
			await page.getByRole('button', { name: 'Browse Playlists', exact: true }).click();
			await page.getByRole('button', { name: title, exact: true }).click();
			const list = page.getByRole('list', { name: 'Tracks results' });
			try {
				await expect(
					list.getByRole('button', { name: 'Play Recording 00001', exact: true })
				).toBeVisible();
				expect(requested).toEqual([0]);
				const play = page.getByRole('button', { name: 'Play all', exact: true });
				await play.click();
				await page.getByRole('button', { name: 'Cancel preparation' }).click();
				await expect(play).toBeEnabled();
				expect(streams).toEqual([]);
			} finally {
				release();
			}
			await expect(list).toHaveAttribute('data-loaded', '10000', { timeout: 20000 });
			expect(Math.max(...requested)).toBeLessThan(10000);
			const target = 9500;
			await list.evaluate((grid, index) => {
				const main = grid.closest('main')!;
				main.scrollTop +=
					grid.getBoundingClientRect().top -
					main.getBoundingClientRect().top +
					(grid.clientHeight * index) / 10000;
			}, target - 1);
			await list.getByRole('button', { name: 'Play Recording 09500', exact: true }).click();
			if (platform === 'iPhone bridge') {
				await expect.poll(async () => (await readAudit(page)).current).toBe('09500');
				expect((await readAudit(page)).pages).toBe(100);
				expect((await readAudit(page)).max).toBeLessThan(1024 * 1024);
			} else await expect.poll(() => streams.includes('09500'), { timeout: 15000 }).toBe(true);
			expect(await list.getByRole('listitem').count()).toBeLessThan(100);

			const firstScanRequests = requested.length;
			await localSignIn(page, server);
			await page.getByRole('button', { name: 'Library', exact: true }).click();
			await page.getByRole('button', { name: 'Browse Playlists', exact: true }).click();
			await page.getByRole('button', { name: title, exact: true }).click();
			await expect(list).toHaveAttribute('data-loaded', '10000');
			expect(requested).toHaveLength(firstScanRequests);
			if (platform === 'iPhone bridge') {
				await page.getByRole('button', { name: 'Shuffle all', exact: true }).click();
				await expect.poll(async () => (await readAudit(page)).shuffled).toBe(true);
				expect((await readAudit(page)).pages).toBe(100);
			}
		}
	);


test('a pinned smart playlist shows the first page while scanning and plays a song near its 10,000-track limit', async ({
	page
}) => {
	const server = 'https://smart-large.example/dn';
	const title = 'Large collection';
	const requested: number[] = [];
	const streams: string[] = [];
	let release!: () => void;
	const secondPage = new Promise<void>((resolve) => (release = resolve));
	await page.addInitScript(
		({ server, title }) => {
			const owner = JSON.stringify([server, 'listener']);
			const id = 'smart-many';
			localStorage.setItem(
				'dn.mobile.smart-playlists.v1.' + owner + '.' + id,
				JSON.stringify({
					id,
					name: title,
					genre: 'Rock',
					kind: 'songs',
					limit: 10000,
					sort: 'title',
					order: 'asc'
				})
			);
			localStorage.setItem(
				'dn.mobile.home-pins.v1.' + owner,
				JSON.stringify({
					pins: [{ id, title, kind: 'smart' }]
				})
			);
		},
		{ server, title }
	);
	await page.route(server + '/api/v3/**', async (route) => {
		const url = new URL(route.request().url());
		const path = url.pathname.split('/api/v3/')[1];
		if (path === 'auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
		if (path === 'auth/login') return route.fulfill({ json: { token: 'fixture' } });
		if (path === 'me')
			return route.fulfill({ json: { id: 'listener', display_name: 'Listener', role: 'user' } });
		if (path === 'library/tracks' && url.searchParams.get('genre') === 'Rock') {
			const offset = Number(url.searchParams.get('after') || 0);
			if (offset && requested.length === 1) await secondPage;
			requested.push(offset);
			const total = 12000;
			const size = Math.min(Number(url.searchParams.get('limit')), total - offset);
			const items = Array.from({ length: size }, (_, i) => {
				const id = String(i + offset + 1).padStart(5, '0');
				return {
					id,
					title: 'Recording ' + id,
					genre: 'Rock',
					artist_name: 'Artist',
					album_title: 'Album',
					duration_seconds: 90,
					art_missing: true
				};
			});
			return route.fulfill({
				json: { items, total, next: offset + size < total ? String(offset + size) : null }
			});
		}
		if (path.startsWith('stream/local/')) {
			streams.push(path.split('/').pop()!);
			return route.fulfill({ body: silentWav(), contentType: 'audio/wav' });
		}
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404 });
	});
	await localSignIn(page, server);
	await page
		.getByRole('region', { name: 'Pinned to Home' })
		.getByRole('button', { name: new RegExp(title) })
		.click();
	expect(streams).toHaveLength(0);
	const list = page.getByRole('list', { name: 'Tracks results' });
	try {
		await expect(
			list.getByRole('button', { name: 'Play Recording 00001', exact: true })
		).toBeVisible();
		expect(requested).toEqual([0]);
		const play = page.getByRole('button', { name: 'Play all', exact: true });
		await play.click();
		await page.getByRole('button', { name: 'Cancel preparation' }).click();
		await expect(play).toBeEnabled();
		expect(streams).toEqual([]);
	} finally {
		release();
	}
	await expect(list).toHaveAttribute('data-loaded', '10000', { timeout: 20000 });
	expect(Math.max(...requested)).toBeLessThan(10000);
	const target = 9500;
	await list.evaluate((grid, index) => {
		const main = grid.closest('main')!;
		main.scrollTop +=
			grid.getBoundingClientRect().top -
			main.getBoundingClientRect().top +
			(grid.clientHeight * index) / 10000;
	}, target - 1);
	await list.getByRole('button', { name: 'Play Recording 09500', exact: true }).click();
	await expect.poll(() => streams.includes('09500'), { timeout: 15000 }).toBe(true);
	expect(await list.getByRole('listitem').count()).toBeLessThan(100);

	const firstScanRequests = requested.length;
	await localSignIn(page, server);
	await page
		.getByRole('region', { name: 'Pinned to Home' })
		.getByRole('button', { name: new RegExp(title) })
		.click();
	await expect(list).toHaveAttribute('data-loaded', '10000');
	expect(requested).toHaveLength(firstScanRequests);
	await page.getByRole('button', { name: 'Shuffle all', exact: true }).click();
	const restore = page.getByRole('button', { name: 'Restore original order', exact: true });
	await expect(restore).toHaveAttribute('aria-pressed', 'true');
	await restore.click();
	await expect(page.getByRole('button', { name: 'Shuffle loaded upcoming tracks', exact: true })).toHaveAttribute('aria-pressed', 'false');
});
