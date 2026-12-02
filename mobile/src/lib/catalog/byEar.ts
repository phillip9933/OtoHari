import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { get, writable, type Writable } from 'svelte/store';
import { DnError, getJson, postJson, type Session } from '../connection';
import { validLocalFileId } from '../offline/tracks';
import { preferredOffline } from '../offline/media';
import { mixNeighbours, type MixPattern } from './soundMix';
import { player, queueOrder, type PlayerTrack } from '../player';
import { cover, path, playerTrack, radioSong, type OnPlay } from './catalog';

type Schema = components['schemas'];
export type BenchTrack = {
	track_id: string;
	title: string;
	artist_name: string;
	album_id: string;
	album_title?: string | null;
	duration_seconds?: number | null;
};
export type SoundBench = { seed?: BenchTrack | null; analysis_version: number; model: string };
export type SoundMatch = BenchTrack & {
	closeness: 'very_close' | 'close' | 'further';
	shared_tags: string[];
};

export async function findSeeds(session: Session, q: string, signal: AbortSignal) {
	const { items } = await getJson<{ items: Schema['TrackView'][] }>(
		session,
		path('/api/v3/library/tracks', {}, { q, limit: 12 }),
		signal
	);
	return items.filter((t) => validLocalFileId(t.id)).map((t) => ({ ...t, track_id: t.id }));
}

function trackRoute(id: string) {
	if (!validLocalFileId(id)) throw Error('Invalid library track.');
	return '/api/v3/library/tracks/' + encodeURIComponent(id);
}

export async function soundMatches(session: Session, id: string, signal: AbortSignal, limit = 10) {
	const result = await getJson<{ tracks: SoundMatch[] }>(
		session,
		trackRoute(id) + '/similar?limit=' + limit,
		signal
	);
	return result.tracks.filter((t) => validLocalFileId(t.track_id));
}

export async function soundMeasures(session: Session, id: string, signal: AbortSignal) {
	const { measures } = await getJson<{ measures: number[] }>(
		session,
		trackRoute(id) + '/sound',
		signal
	);
	if (measures.length !== 200 || !measures.every(Number.isFinite))
		throw Error('Invalid sound measurements.');
	return measures;
}

// Both traces use a single range, so equal heights represent equal stored measurements.
export function traces(seed: number[], match: number[]) {
	const low = Math.min(...seed, ...match);
	const span = Math.max(...seed, ...match) - low;
	return [seed, match].map((values) =>
		values
			.map((value, i) => i + ',' + (span ? 47 - (44 * (value - low)) / span : 25).toFixed(2))
			.join(' ')
	);
}

export function soundSong(track: BenchTrack): PlayerTrack {
	return {
		...playerTrack(
			track.track_id,
			track.title,
			track.artist_name,
			track.album_title ?? '',
			cover(null, track.album_id),
			track.duration_seconds
		),
		albumId: track.album_id
	};
}

type Vote = 'more_like' | 'not_this';
type Station = {
	pattern?: MixPattern;
	seed: BenchTrack;
	order: string;
	more_like: string[];
	not_this: string[];
};
const stations = new WeakMap<Session, Writable<Station | null>>();
export function stationFor(session: Session) {
	let store = stations.get(session);
	if (!store) {
		store = writable<Station | null>(null);
		stations.set(session, store);
	}
	return store;
}

async function stationPlan(
	session: Session,
	seed: BenchTrack,
	queued: PlayerTrack[],
	more: string[],
	less: string[],
	signal: AbortSignal
) {
	const plan = await postJson<Schema['RadioPlanResponse']>(
		session,
		path('/api/v3/discover/radio/plan'),
		{
			seed_type: 'track',
			seed_id: seed.track_id,
			mode: 'library',
			sound_only: true,
			count: 15,
			more_like: more,
			not_this: less,
			station_tracks: queued.slice(-500).map((t) => ({
				local_track_id: t.id,
				track_name: t.title,
				artist_name: t.artist,
				artist_mbid: t.artistMbid,
				recording_mbid: t.recordingMbid
			}))
		},
		signal
	);
	const seen = new Set([...queued.map((t) => t.id), ...less]);
	return plan.tracks.flatMap((row) => {
		const id = row.local_file_id;
		if (!row.in_library || !validLocalFileId(id) || seen.has(id)) return [];
		seen.add(id);
		return [radioSong(row, id)];
	});
}

export function previewSoundMix(
	session: Session,
	pattern: MixPattern,
	seed: Pick<PlayerTrack, 'id' | 'artist'>,
	queued: PlayerTrack[],
	signal: AbortSignal
) {
	return mixNeighbours(
		pattern,
		seed,
		queued,
		async (id) => {
			try {
				return (await soundMatches(session, id, signal, 50)).map(soundSong);
			} catch (error) {
				// A file can disappear between hops. Keep the matches we already found.
				if (id !== seed.id && error instanceof DnError && error.status === 404) return [];
				throw error;
			}
		},
		signal
	);
}

// A foreground station asks for more as the remaining queue runs low. It relinquishes
// the queue on manual edits or sign-out; the native player can finish its loaded songs.
let stopRefill: (() => void) | undefined;
function refillStation(session: Session) {
	stopRefill?.();
	const store = stationFor(session);
	let pending: AbortController | undefined;
	let retryAfter = 0;
	const timer = setInterval(async () => {
		if (pending || document.hidden) return;
		const station = get(store);
		const state = get(player);
		if (!station || queueOrder(state) !== station.order) {
			stop();
			return;
		}
		if (!state.playing || state.tracks.length - state.index - 1 > 5 || Date.now() < retryAfter)
			return;
		const request = new AbortController();
		pending = request;
		try {
			if (station.pattern && (!navigator.onLine || (await preferredOffline(session)))) return;
			const tracks = station.pattern
				? await previewSoundMix(
						session,
						station.pattern,
						station.pattern === 'trail'
							? state.tracks[state.tracks.length - 1]
							: soundSong(station.seed),
						state.tracks,
						request.signal
					)
				: await stationPlan(
						session,
						station.seed,
						state.tracks,
						station.more_like,
						station.not_this,
						request.signal
					);
			if (
				request.signal.aborted ||
				get(store) !== station ||
				queueOrder(get(player)) !== station.order
			)
				return;
			if (!tracks.length) {
				store.set(null);
				stop();
				return;
			}
			await player.enqueue(tracks, session, 'end');
			if (!request.signal.aborted && get(store) === station)
				store.set({ ...station, order: queueOrder(get(player)) });
		} catch {
			retryAfter = Date.now() + 60_000;
		} finally {
			pending = undefined;
		}
	}, 5000);
	function stop() {
		clearInterval(timer);
		pending?.abort();
		if (stopRefill === stop) stopRefill = undefined;
	}
	stopRefill = stop;
}

export async function startSoundStation(
	session: Session,
	seed: BenchTrack,
	onplay: OnPlay,
	signal: AbortSignal
) {
	const before = queueOrder(get(player));
	const tracks = await stationPlan(session, seed, [], [], [], signal);
	signal.throwIfAborted();
	if (!tracks.length || queueOrder(get(player)) !== before) return false;
	await onplay(tracks, 0);
	const state = get(player);
	if (state.tracks.length !== tracks.length || !state.tracks.every((t, i) => t.id === tracks[i].id))
		return false;
	stationFor(session).set({ seed, order: queueOrder(state), more_like: [], not_this: [] });
	refillStation(session);
	return true;
}

// Put the newly steered songs next without interrupting the current song or clearing the queue.
export async function steerSoundStation(session: Session, kind: Vote, signal: AbortSignal) {
	const soundStation = stationFor(session);
	const station = get(soundStation),
		state = get(player);
	const id = state.tracks[state.index]?.id;
	if (!station || station.order !== queueOrder(state) || !id) return false;
	const more = station.more_like.filter((t) => t !== id),
		less = station.not_this.filter((t) => t !== id);
	(kind === 'more_like' ? more : less).push(id);
	const more_like = more.slice(-50),
		not_this = less.slice(-50);
	stopRefill?.();
	let tracks: PlayerTrack[];
	try {
		tracks = await stationPlan(session, station.seed, state.tracks, more_like, not_this, signal);
	} catch (cause) {
		if (get(soundStation) === station && queueOrder(get(player)) === station.order)
			refillStation(session);
		throw cause;
	}
	signal.throwIfAborted();
	const latest = get(player);
	if (
		get(soundStation) !== station ||
		latest.tracks[latest.index]?.id !== id ||
		queueOrder(latest) !== station.order
	)
		return false;
	if (tracks.length) await player.enqueue(tracks, session, 'next');
	const next = get(player);
	if (
		(tracks.length && !tracks.every((t) => next.tracks.some((queued) => queued.id === t.id))) ||
		get(soundStation) !== station ||
		next.tracks[next.index]?.id !== id
	)
		return false;
	soundStation.set({ ...station, order: queueOrder(next), more_like, not_this });
	if (kind === 'not_this') {
		if (next.index === next.tracks.length - 1 && tracks.length === 0)
			await player.setPlaying(false);
		else await player.next();
	}
	refillStation(session);
	return tracks.length > 0;
}

// Attach a DJ only to the new queue the listener explicitly started. Other queue edits end the mix.
export async function startSoundMix(
	session: Session,
	pattern: MixPattern,
	seed: PlayerTrack,
	neighbours: PlayerTrack[]
) {
	const tracks = [seed, ...neighbours];
	await player.setQueue(tracks, 0, session);
	const state = get(player);
	if (state.tracks.length !== tracks.length || !state.tracks.every((t, i) => t.id === tracks[i].id))
		return;
	stationFor(session).set({
		pattern,
		seed: {
			track_id: seed.id,
			title: seed.title,
			artist_name: seed.artist,
			album_id: seed.albumId ?? '',
			album_title: seed.album,
			duration_seconds: seed.duration
		},
		order: queueOrder(state),
		more_like: [],
		not_this: []
	});
	refillStation(session);
}
export function finishSoundMix(session: Session) {
	const store = stationFor(session);
	const station = get(store);
	if (!station?.pattern || station.order !== queueOrder(get(player))) return;
	stopRefill?.();
	store.set(null);
}
