import { expect, test } from '@playwright/test';
import { fileURLToPath } from 'node:url';
import { createServer, type ViteDevServer } from 'vite';
import type { YearReview, YearReviewSong } from '../src/lib/year/review';

type YearModule = typeof import('../src/lib/year/review');
let yearApi: YearModule;
let loader: ViteDevServer;
const storage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
test.beforeAll(async () => {
	const stored = new Map<string, string>();
	Object.defineProperty(globalThis, 'localStorage', {
		configurable: true,
		value: {
			getItem: (key: string) => stored.get(key) ?? null,
			setItem: (key: string, value: string) => stored.set(key, value),
			removeItem: (key: string) => stored.delete(key)
		}
	});
	// Use the app's module resolution for Svelte and Capacitor without a listening socket.
	loader = await createServer({
		root: fileURLToPath(new URL('../', import.meta.url)),
		configFile: false,
		server: { middlewareMode: true, ws: false, watch: null },
		optimizeDeps: { noDiscovery: true }
	});
	yearApi = (await loader.ssrLoadModule('/src/lib/year/review.ts')) as YearModule;
});
test.afterAll(async () => {
	await loader?.close();
	if (storage) Object.defineProperty(globalThis, 'localStorage', storage);
	else Reflect.deleteProperty(globalThis, 'localStorage');
});

const session = {
	serverUrl: 'https://year.example/dn',
	userId: 'listener',
	token: 'synthetic',
	displayName: 'Listener'
};
const song = (id: string | null, album: string, plays: number): YearReviewSong => ({
	id,
	name: 'Song ' + id,
	artist_name: 'First Artist',
	album_id: album,
	album_name: 'Fixture',
	release_group_mbid: null,
	cover_available: true,
	art_missing: false,
	plays
});
const review: YearReview = {
	year: 2025,
	zone: 'Asia/Tokyo',
	state: 'complete',
	first_day: '2025-01-01',
	last_day: '2025-12-31',
	plays: 370,
	artists: 7,
	days_played: 124,
	listened_ms: 45_000_000,
	plays_without_length: 5,
	months: Array(12).fill(1),
	busiest_month: null,
	longest_streak: null,
	new_artists: null,
	busiest_day: null,
	first_play: null,
	top_albums: [],
	top_songs: [song('one', 'album-a', 5), song(null, 'gone', 4), song('two', 'album-b', 3)],
	top_artists: [{ id: 'artist', mbid: null, name: 'First Artist', plays: 70, art_missing: true }]
};

type Handler = (url: URL, init: RequestInit) => Response;
const json = (value: unknown, status = 200) => Response.json(value, { status });
async function withServer(handler: Handler, run: () => Promise<void>) {
	const original = globalThis.fetch;
	globalThis.fetch = async (input, init = {}) => {
		const url = new URL(String(input));
		expect(url.origin + url.pathname).toContain(session.serverUrl + '/api/v3/');
		expect(new Headers(init.headers).get('Authorization')).toBe('Bearer synthetic');
		return handler(url, init);
	};
	try {
		await run();
	} finally {
		globalThis.fetch = original;
	}
}

test('DN year reads use the listener timezone and preserve rankings without local copies', async () => {
	const { getYearReview, listReviewYears, recapTracks } = yearApi;
	const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
	let status = 200;
	await withServer(
		(url) => {
			expect(url.searchParams.get('zone')).toBe(zone);
			if (status !== 200) return json({}, status);
			return url.pathname.endsWith('/2025') ? json(review) : json({ years: [review, { year: 0 }] });
		},
		async () => {
			expect((await listReviewYears(session))?.map((s) => s.year)).toEqual([2025]);
			const year = await getYearReview(session, 2025);
			expect(year.top_songs).toHaveLength(3);
			expect(recapTracks(year).map((t) => t.id)).toEqual(['one', 'two']);
			expect(recapTracks({ ...year, top_songs: [song('..', 'album-a', 2)] })).toHaveLength(0);
			status = 404;
			expect(await listReviewYears(session)).toBeNull();
			status = 503;
			await expect(listReviewYears(session)).rejects.toMatchObject({ status: 503 });
		}
	);
});

test('recap tags and artist minutes use exact files and only the ranked plays', async () => {
	const { getRecapInsights } = yearApi;
	const queried: string[] = [];
	await withServer(
		(url) => {
			expect(url.pathname).toBe('/dn/api/v3/library/tracks');
			const id = url.searchParams.get('album_id');
			const first = id === 'album-a';
			expect(url.searchParams.get('q')).toBe('Song ' + (first ? 'one' : 'two'));
			expect(Number(url.searchParams.get('limit'))).toBeLessThanOrEqual(100);
			queried.push(id!);
			return json({
				items: [
					{
						id: 'an unrelated pressing',
						album_id: id,
						duration_seconds: 900,
						genre: 'Wrong',
						artist_id: 'artist'
					},
					{
						id: first ? 'one' : 'two',
						album_id: id,
						duration_seconds: first ? 120 : 60,
						genre: first ? '  Acid   Jazz ' : 'acid jazz',
						artist_id: 'artist'
					}
				]
			});
		},
		async () => {
			expect(await getRecapInsights(session, review)).toEqual({
				genres: [{ name: 'Acid Jazz', plays: 8 }],
				artistMinutes: [{ name: 'First Artist', minutes: 13 }]
			});
			expect(queried.sort()).toEqual(['album-a', 'album-b']);
		}
	);
});

test('a recap playlist recovers lost create, append and rename responses without duplicates', async () => {
	const { saveRecapPlaylist } = yearApi;
	const mine = {
		id: 'personal',
		name: 'Your Year 2025',
		source_ref: null as string | null,
		is_owner: true,
		is_shared: false,
		is_public: false,
		is_redacted: false,
		track_count: 0
	};
	const shared = { ...mine, id: 'someone-elses', source_ref: 'otohari-year:2025', is_owner: false };
	let ours: typeof mine | undefined;
	let creates = 0,
		adds = 0,
		renames = 0;
	await withServer(
		(url, init) => {
			if (init.method === 'GET')
				return json({ playlists: [mine, shared, ...(ours ? [ours] : [])] });
			const body = JSON.parse(String(init.body));
			if (url.pathname.endsWith('/playlists')) {
				expect(body.source_ref).toBe('otohari-year:2025');
				expect(body.is_public).toBeUndefined();
				ours = { ...mine, id: 'owned', ...body };
				creates++;
			} else if (url.pathname.endsWith('/owned/tracks') && ours) {
				expect(body.tracks.map((t: { track_source_id: string }) => t.track_source_id)).toEqual([
					'one',
					'two'
				]);
				ours.track_count += body.tracks.length;
				adds++;
			} else if (url.pathname.endsWith('/owned') && init.method === 'PUT' && ours) {
				ours.name = body.name;
				renames++;
			} else throw Error('Unexpected playlist mutation');
			throw Error('Connection lost after the write');
		},
		async () => {
			for (let i = 0; i < 3; i++)
				await expect(saveRecapPlaylist(session, review)).rejects.toThrow(/lost/);
			expect(
				await Promise.all([saveRecapPlaylist(session, review), saveRecapPlaylist(session, review)])
			).toEqual(Array(2).fill({ id: 'owned', name: 'Your Year 2025' }));
			expect([creates, adds, renames]).toEqual([1, 1, 1]);
			expect(ours!.track_count).toBe(2);
			expect(mine.track_count).toBe(0);
			// An intentionally cleared and renamed snapshot stays the listener's.
			ours!.name = 'Kept songs';
			ours!.track_count = 0;
			expect(await saveRecapPlaylist(session, review)).toEqual({
				id: 'owned',
				name: 'Kept songs'
			});
		}
	);
});

test('a second device cannot populate another pending draft or write into a shared draft', async () => {
	const draft = {
		id: 'pending',
		name: 'Your Year 2025 [OH-12345678-abcd]',
		source_ref: 'otohari-year:2025',
		is_owner: true,
		is_redacted: false,
		track_count: 0,
		is_public: false,
		is_shared: false
	};
	let writes = 0;
	await withServer(
		(_url, init) => {
			if (init.method !== 'GET') writes++;
			return json({ playlists: [draft] });
		},
		async () => {
			await expect(yearApi.saveRecapPlaylist(session, review)).rejects.toThrow(
				/device that started/
			);
			draft.is_shared = true;
			await expect(yearApi.saveRecapPlaylist(session, review)).rejects.toThrow(/private/);
			expect(writes).toBe(0);
		}
	);
});

test('DN 3.4 recap uses whole-year genres and artist times without library lookups', async () => {
	const annual = { ...review, top_genres: [{ name: 'Soul', plays: 81 }], songs: 93,
		top_artists: review.top_artists.map(a => ({ ...a, listened_ms: 7_200_000 })) };
	await withServer(url => {
		expect(url.pathname).toBe('/dn/api/v3/me/year-in-review/2025');
		return json(annual);
	}, async () => {
		const data = await yearApi.getYearReview(session, 2025);
		expect(data.songs).toBe(93);
		expect(data.top_artists[0].listened_ms).toBe(7_200_000);
		expect((await yearApi.getRecapInsights(session, data)).genres).toEqual(annual.top_genres);
		expect((await yearApi.getRecapInsights(session, { ...data, top_genres: [] })).genres).toEqual([]);
	});
});
