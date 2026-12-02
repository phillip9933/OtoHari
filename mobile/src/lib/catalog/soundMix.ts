import { validLocalFileId } from '../offline/tracks';
import type { PlayerTrack } from '../player';

export function canSeedSoundMix(track: PlayerTrack) {
	return (
		validLocalFileId(track.id) &&
		track.streamUrl?.split('?')[0].endsWith('/api/v3/stream/local/' + encodeURIComponent(track.id))
	);
}

// Neighbours arrive in DN's cosine-distance order. Never infer tempo or key from that rank.
export type MixPattern = 'close' | 'trail' | 'artists';
type Song = { id: string; artist: string };

export async function mixNeighbours<T extends Song>(
	pattern: MixPattern,
	seed: Song,
	excluded: readonly Song[],
	find: (id: string) => Promise<T[]>,
	signal: AbortSignal
): Promise<T[]> {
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
				.slice(0, 12)
				.map(({ song }) => song);
		}
		if (pattern === 'close') return fresh.slice(0, 12);
		const leg = fresh.slice(0, 3);
		if (!leg.length) break;
		batch.push(...leg);
		anchor = leg[leg.length - 1];
		for (const song of leg) seen.add(song.id);
	}
	return batch;
}
