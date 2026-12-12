import { expect, test, type Page } from '@playwright/test';
import { localSignIn } from './fixtures/localSignIn';
import { emptyBoardRead } from './fixtures/emptyBoardRead';
import { silentWav } from './fixtures/silentWav';
import { seedOfflineMusic } from './fixtures/offlineMusic';

const server = 'https://library.example/dn';

async function stockRoutes(page: Page) {
	const queueRequests: string[] = [];
	await page.route(server + '/api/v3/**', async (route) => {
		const path = new URL(route.request().url()).pathname.replace('/dn/api/v3', '');
		if (path.startsWith('/playback/queues')) queueRequests.push(path);
		if (path === '/auth/providers') return route.fulfill({ json: { local: true, oidc: false } });
		if (path === '/auth/login') return route.fulfill({ json: { token: 'test-token' } });
		if (path === '/me')
			return route.fulfill({ json: { id: 'listener', display_name: 'Listener' } });
		if (path === '/playlists') return route.fulfill({ json: { playlists: [] } });
		if (path.startsWith('/stream/local/'))
			return route.fulfill({ body: silentWav(60), contentType: 'audio/wav' });
		if (await emptyBoardRead(route)) return;
		return route.fulfill({ status: 404, json: {} });
	});
	return queueRequests;
}
async function openSheet(page: Page) {
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Saved queues', exact: true }).click();
	return page.getByRole('dialog', { name: 'Saved queues' });
}
async function seedQueue(page: Page, name: string, count: number) {
	await page.evaluate(
		async ({ name, count, server }) => {
			const db = await new Promise<IDBDatabase>((resolve, reject) => {
				const req = indexedDB.open('otohari.device-queues', 1);
				req.onsuccess = () => resolve(req.result);
				req.onerror = () => reject(req.error);
			});
			const snapshot = {
				track_ids: Array.from({ length: count }, (_, i) => 's' + (i % (count / 2))),
				cursor: count === 6 ? 4 : 1,
				up_next: count === 6 ? [2, 1] : undefined,
				position_ms: 4500,
				repeat: 'all',
				shuffle_order: Array.from({ length: count }, (_, i) => count - i - 1)
			};
			const tracks = snapshot.track_ids.slice(0, count / 2).map((id) => ({
				id,
				title: id,
				artist: 'Artist',
				album: 'Album',
				duration: 60,
				streamUrl: '/api/v3/stream/local/' + id
			}));
			const tx = db.transaction(['names', 'contents'], 'readwrite');
			const key = [server, 'listener', 'fixture'];
			tx.objectStore('names').put({ id: 'fixture', name, count }, key);
			tx.objectStore('contents').put({ snapshot, tracks }, key);
			tx.objectStore('names').put({ id: 'other', name: 'Private queue', count: 1 }, [
				server,
				'different-account',
				'other'
			]);
			await new Promise<void>((resolve, reject) => {
				tx.oncomplete = () => resolve();
				tx.onabort = () => reject(tx.error);
			});
			db.close();
		},
		{ name, count, server }
	);
}
async function priorityMarkers(page: Page) {
	return page.evaluate(async () => {
		const db = await new Promise<IDBDatabase>((resolve) => {
			const req = indexedDB.open('otohari.device-queues');
			req.onsuccess = () => resolve(req.result);
		});
		const snapshots = await new Promise<{ snapshot: { up_next?: number[] } }[]>((resolve) => {
			const req = db.transaction('contents').objectStore('contents').getAll();
			req.onsuccess = () => resolve(req.result);
		});
		db.close();
		return snapshots.map((s) => s.snapshot.up_next ?? []);
	});
}
test('saves, restores, renames and deletes device queues across restarts on stock DN', async ({
	page
}) => {
	const requests = await stockRoutes(page);
	await localSignIn(page, server);
	await page.getByRole('button', { name: 'Library', exact: true }).click();
	await page.getByRole('button', { name: 'Browse Playlists', exact: true }).click();
	await expect(page.getByRole('button', { name: 'Saved queues', exact: true })).toHaveCount(0);
	await page.getByRole('button', { name: 'Back to Library', exact: true }).click();
	let dialog = await openSheet(page);
	await expect(dialog.getByText('No saved queues yet.')).toBeVisible();
	await seedQueue(page, 'Morning', 6);
	const open = page.getByRole('button', { name: 'Saved queues', exact: true });
	await dialog.getByRole('button', { name: 'Close Saved queues' }).click();
	await open.click();
	await expect(dialog.getByText('Private queue')).toHaveCount(0);
	await dialog.getByRole('button', { name: 'Load queue · Morning', exact: true }).click();
	await expect(dialog).toBeHidden();
	await page.getByRole('button', {name: /^Open player for /}).click();
	await page.getByRole('button', {name: 'Show play queue'}).click();
	await expect(page.getByRole('heading', {name: 'Play queue'}).locator('..').getByText('Morning', {exact: true})).toBeVisible();
	await expect(page.getByRole('button', {name: 'Find similar tracks'})).toHaveCount(0);
	await page.getByRole('button', {name: 'Hide play queue'}).click();
	await page.keyboard.press('Escape');
	await open.click();
	await dialog.getByLabel('Queue name').fill('Train');
	await dialog.getByRole('button', { name: 'Save current queue' }).click();
	await expect(dialog.getByRole('button', { name: 'Load queue · Train', exact: true })).toBeVisible();
	await dialog.getByRole('button', { name: 'Close Saved queues' }).click();
	const savedPriority = await priorityMarkers(page);
	expect(savedPriority).toEqual([
		[2, 1],
		[2, 1]
	]);
	await localSignIn(page, server);
	dialog = await openSheet(page);
	await dialog.getByRole('button', { name: 'Rename Train' }).click();
	await dialog.getByLabel('New queue name').fill('Commute');
	await dialog.getByRole('button', { name: 'Save name' }).click();
	await expect(dialog.getByRole('button', { name: 'Load queue · Commute', exact: true })).toBeVisible();
	await seedOfflineMusic(page, server, 'listener', true, [
		{
			track: {
				id: 's1',
				title: 'Downloaded song',
				artist: 'Artist',
				album: 'Album',
				duration: 60,
				streamUrl: '/api/v3/stream/local/s1'
			},
			origin: 'downloaded'
		}
	]);
	await dialog.getByRole('button', { name: 'Load queue · Commute', exact: true }).click();
	await expect(dialog.getByText(/Unavailable tracks/)).toContainText('(4)');
	await dialog.getByRole('button', { name: 'Restore available tracks' }).click();
	await expect(dialog).toBeHidden();
	await open.click();
	await dialog.getByLabel('Queue name').fill('Available');
	await dialog.getByRole('button', { name: 'Save current queue' }).click();
	await expect(dialog.getByRole('button', { name: 'Load queue · Available', exact: true })).toBeVisible();
	expect(await priorityMarkers(page)).toContainEqual([0]);
	await dialog.getByRole('button', { name: 'Delete Available' }).click();
	await dialog.getByRole('button', { name: 'Delete', exact: true }).click();
	await expect(dialog.getByRole('button', { name: 'Load queue · Available', exact: true })).toHaveCount(0);
	expect(requests).toEqual([]);
});
test('a 10,000-occurrence queue is staged in bounded pages before the live queue changes', async ({
	page
}) => {
	test.setTimeout(90000);
	await page.addInitScript(() => {
		const methods = {
			App: ['addListener'],
			Browser: ['open'],
			SecureStorage: ['internalGetItem', 'internalSetItem', 'internalRemoveItem'],
			DNRead: ['read', 'cancel'],
			CapacitorHttp: ['request'],
			DNOffline: ['options', 'snapshot', 'historySettings', 'addListener', 'removeListener'],
			DNPlayer: [
				'getState',
				'restore',
				'storeSmartPage',
				'discardSmartQueue',
				'readSmartQueuePage',
				'setQueue',
				'setSession',
				'clearSession',
				'addListener'
			]
		};
		const storage = new Map<string, string>(),
			pages = new Map<string, string[][]>();
		const audit = { activated: 0, staged: 0, discarded: 0, ids: 0, max: 0, fail: true };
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
			queueAudit: audit,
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
						if (method === 'internalSetItem') storage.set(k, String(o.data));
						return { success: true, data: storage.get(k) ?? null };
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
						audit.max = Math.max(audit.max, new TextEncoder().encode(data).length);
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
						const start = Number(o.start),
							snapshot = String(o.snapshot);
						if (audit.fail && start === 200) {
							audit.fail = false;
							throw Error('Interrupted staging.');
						}
						const list = pages.get(snapshot) ?? [];
						list[start / 100] = (o.tracks as { id: string }[]).map((t) => t.id);
						pages.set(snapshot, list);
						audit.staged++;
						audit.max = Math.max(audit.max, new TextEncoder().encode(JSON.stringify(o)).length);
						return;
					}
					if (method === 'discardSmartQueue') {
						if (pages.delete(String(o.snapshot))) audit.discarded++;
						return;
					}
					if (method === 'readSmartQueuePage') {
						audit.ids++;
						const rows = pages.get(String(o.snapshot))!;
						return {
							tracks: rows[Number(o.start) / 100].map((id) => ({
								id,
								title: id,
								artist: 'Artist',
								album: 'Album',
								duration: 60,
								streamUrl: '/api/v3/stream/local/' + id
							}))
						};
					}
					if (method === 'setQueue') {
						const c = o.continuation as {
							smartSnapshot: string;
							smartOrder: string;
							loaded: number;
							total: number;
						};
						const bytes = atob(c.smartOrder),
							current = o.tracks as { id: string; smartIndex?: number }[];
						const source = (n: number) =>
							bytes.charCodeAt(n * 2) * 256 + bytes.charCodeAt(n * 2 + 1);
						if (pages.get(c.smartSnapshot)?.length !== 100 || current.length > 100)
							throw Error('Incomplete staging.');
						current.forEach((t, i) => {
							t.smartIndex = source(c.loaded - current.length + i);
						});
						audit.activated++;
						state = {
							tracks: current,
							queueServer: o.serverUrl,
							queueUser: o.userId,
							index: o.index,
							position: o.positionSeconds,
							duration: 60,
							playing: o.playing,
							repeat: o.savedRepeat,
							upNext: [],
							shuffled: true,
							queueVersion: 'complete',
							error: null,
							savedQueueSource: {
								snapshot: c.smartSnapshot,
								loaded: c.loaded,
								total: c.total,
								order: c.smartOrder,
								shuffled: true
							},
							libraryWindow: {
								loaded: c.loaded,
								total: c.total,
								offset: c.loaded - current.length,
								more: c.loaded < c.total
							}
						};
					}
					return state;
				}
			}
		});
	});
	const requests = await stockRoutes(page);
	await localSignIn(page, server);
	const dialog = await openSheet(page),
		open = page.getByRole('button', { name: 'Saved queues', exact: true });
	await expect(dialog.getByText('No saved queues yet.')).toBeVisible();
	await seedQueue(page, 'Train ride', 10000);
	await dialog.getByRole('button', { name: 'Close Saved queues' }).click();
	await open.click();
	const train = dialog.getByRole('button', { name: 'Load queue · Train ride', exact: true });
	await train.click();
	await expect(dialog.getByText('Interrupted staging.')).toBeVisible();
	const audit = () =>
		page.evaluate(
			() =>
				(window as unknown as { queueAudit: { activated: number; ids: number; max: number } })
					.queueAudit
		);
	expect(await audit()).toMatchObject({ activated: 0, discarded: 1 });
	await train.click();
	await expect(dialog).toBeHidden();
	expect((await audit()).activated).toBe(1);
	await open.click();
	await dialog.getByLabel('Queue name').fill('Return');
	await dialog.getByRole('button', { name: 'Save current queue' }).click();
	await expect(dialog.getByRole('button', { name: 'Load queue · Return', exact: true })).toBeVisible({
		timeout: 30000
	});
	const saved = await page.evaluate(async () => {
		const db = await new Promise<IDBDatabase>((resolve) => {
			const r = indexedDB.open('otohari.device-queues', 1);
			r.onsuccess = () => resolve(r.result);
		});
		const data = await new Promise<
			{
				snapshot: {
					cursor: number;
					position_ms: number;
					repeat: string;
					track_ids: string[];
					shuffle_order: number[];
				};
			}[]
		>((resolve, reject) => {
			const r = db.transaction('contents').objectStore('contents').getAll();
			r.onsuccess = () => resolve(r.result);
			r.onerror = () => reject(r.error);
		});
		db.close();
		return data;
	});
	expect(saved).toHaveLength(2);
	expect(saved[0].snapshot).toEqual(saved[1].snapshot);
	expect((await audit()).ids).toBe(100);
	expect((await audit()).max).toBeLessThan(1024 * 1024);
	expect(requests).toEqual([]);
});
