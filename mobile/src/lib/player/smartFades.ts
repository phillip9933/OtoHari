import { audioLevels } from './audioAnalysis';
import type { PlayerTrack } from '../player';

const binSeconds = 0.1;
const quietLevel = 0.063;

export function albumSequence(a: PlayerTrack, b: PlayerTrack) {
	const artist = a.albumArtist || a.artist;
	const sameAlbum =
		a.albumId && b.albumId
			? a.albumId === b.albumId
			: a.album &&
				a.album.toLowerCase() === b.album.toLowerCase() &&
				artist &&
				artist.toLowerCase() === (b.albumArtist || b.artist).toLowerCase();
	const disc = a.discNumber || 1,
		nextDisc = b.discNumber || 1;
	return (
		!!sameAlbum &&
		!!a.trackNumber &&
		!!b.trackNumber &&
		((disc === nextDisc && b.trackNumber === a.trackNumber + 1) ||
			(nextDisc === disc + 1 && b.trackNumber === 1))
	);
}

type Edge = { duration: number; levels: number[] };
type MeasuredEdge = { seconds: number; edge: Edge };
const heads = new WeakMap<Blob, MeasuredEdge>(),
	tails = new WeakMap<Blob, MeasuredEdge>();
async function edge(
	blob: Blob,
	side: 'head' | 'tail',
	duration: number | undefined,
	signal: AbortSignal,
	seconds: number
) {
	const cache = side === 'tail' ? tails : heads;
	const hit = cache.get(blob);
	if (hit?.seconds === seconds) return hit.edge;
	const value = await audioLevels(blob, side, duration, signal, seconds);
	if (value && !signal.aborted) cache.set(blob, { seconds, edge: value });
	return value;
}
function quietSeconds(levels: number[]) {
	const loud = levels.findIndex((v) => v > quietLevel);
	const bins = loud < 0 ? levels.length : loud;
	return bins >= 2 ? bins * binSeconds : 0;
}

// null means analysis was unavailable. A measured zero keeps an already clean boundary at unity.
export async function smartOverlap(
	outgoing: Blob,
	current: PlayerTrack,
	incoming: Blob,
	next: PlayerTrack,
	signal: AbortSignal,
	maxOverlap: number
) {
	if (albumSequence(current, next)) return 0;
	const tail = await edge(outgoing, 'tail', current.duration, signal, maxOverlap);
	if (!tail || signal.aborted) return null;
	const head = await edge(incoming, 'head', next.duration, signal, maxOverlap);
	if (!head || signal.aborted) return null;
	const cap = Math.min(maxOverlap, tail.duration / 2, head.duration / 2);
	const quiet = Math.min(cap, quietSeconds(tail.levels) + quietSeconds(head.levels));
	return quiet >= 0.4 ? quiet : 0;
}

// Complementary gains keep the mix at or below unity for correlated tracks.
export function smartFadeGain(progress: number) {
	const t = Math.max(0, Math.min(1, progress));
	return t * t * (3 - 2 * t);
}
