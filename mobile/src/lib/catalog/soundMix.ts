import { validLocalFileId } from '../offline/tracks';
import type { PlayerTrack } from '../player';

export function canSeedSoundMix(track: PlayerTrack) {
	return (
		validLocalFileId(track.id) &&
		track.streamUrl?.split('?')[0].endsWith('/api/v3/stream/local/' + encodeURIComponent(track.id))
	);
}

// Neighbours arrive in DN's cosine-distance order. Never infer tempo or key from that rank.
export type MixPattern = 'close' | 'trail' | 'artists' | 'albums' | 'detour' | 'contrast';
export type MixSeed = {
	id: string;
	artist: string;
	albumId?: string;
	album?: string;
	albumArtist?: string;
};
const batchSize = 12;
const nameKey = (value: string | undefined) =>
	(value ?? '').normalize('NFKC').trim().replace(/\s+/g, ' ').toLowerCase();

function albumTour<T extends MixSeed>(queued: readonly MixSeed[], fresh: T[]) {
	const ids = new Set<string>(),
		names = new Set<string>(),
		namesWithoutId = new Set<string>();
	function remember(song: MixSeed) {
		const id = song.albumId?.trim();
		const title = nameKey(song.album),
			artist = nameKey(song.albumArtist) || nameKey(song.artist);
		const name = title && artist ? JSON.stringify([artist, title]) : '';
		// IDs distinguish editions with identical titles. A row missing its ID
		// can use album artist and title to recognise an album already in the mix.
		const newAlbum = id ? !ids.has(id) && !namesWithoutId.has(name) : !!name && !names.has(name);
		if (id) ids.add(id);
		else if (name && newAlbum) namesWithoutId.add(name);
		if (name) names.add(name);
		return newAlbum;
	}
	queued.forEach(remember);
	return fresh.filter(remember).slice(0, batchSize);
}

export async function mixNeighbours<T extends MixSeed>(
	pattern: MixPattern,
	seed: MixSeed,
	excluded: readonly MixSeed[],
	find: (id: string) => Promise<T[]>,
	signal: AbortSignal
): Promise<T[]> {
	signal.throwIfAborted();
	const seedArtist = nameKey(seed.artist);
	if (pattern === 'detour' && !seedArtist) return [];
	const seen = new Set([seed.id, ...excluded.map((song) => song.id)]);
	const batch: T[] = [];
	let anchor = seed;
	for (let hop = 0; hop < (pattern === 'trail' ? 4 : 1); hop++) {
		signal.throwIfAborted();
		const candidates = await find(anchor.id);
		signal.throwIfAborted();
		const distinct = new Set(seen);
		const fresh = candidates.filter((song) => {
			if (distinct.has(song.id)) return false;
			distinct.add(song.id);
			return true;
		});
		if (pattern === 'albums') return albumTour([seed, ...excluded], fresh);
		if (pattern === 'detour')
			return fresh
				.filter((song) => {
					const artist = nameKey(song.artist);
					return artist && artist !== seedArtist;
				})
				.slice(0, batchSize);
		if (pattern === 'contrast') {
			// Continue alternating even if the previous batch had an odd number of songs.
			let nearest = seen.size % 2 === 1;
			let left = 0,
				right = fresh.length - 1;
			while (left <= right && batch.length < batchSize) {
				batch.push(nearest ? fresh[left++] : fresh[right--]);
				nearest = !nearest;
			}
			return batch;
		}
		if (pattern === 'artists') {
			// First take each artist's nearest match, then each artist's second, and so on.
			const appearances = new Map<string, number>();
			return fresh
				.map((song) => {
					const artist = song.artist.trim().toLowerCase();
					const turn = appearances.get(artist) ?? 0;
					appearances.set(artist, turn + 1);
					return { song, turn };
				})
				.sort((a, b) => a.turn - b.turn)
				.slice(0, batchSize)
				.map(({ song }) => song);
		}
		if (pattern === 'close') return fresh.slice(0, batchSize);
		const leg = fresh.slice(0, 3);
		if (!leg.length) break;
		batch.push(...leg);
		anchor = leg[leg.length - 1];
		for (const song of leg) seen.add(song.id);
	}
	return batch;
}
