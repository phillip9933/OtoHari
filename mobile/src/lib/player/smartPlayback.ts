import { Capacitor } from '@capacitor/core';
import type { Session } from '../connection';
import { playbackAddresses, type PlayerTrack } from '../player';
import { queueSizeCheck } from '../catalog/libraryQueue';
import { maxSmartTracks } from '../catalog/smartRules';
import { attachBrowserSmartSnapshot, refillSize, type LibraryContinuation } from './libraryWindow';
import { stageNamedQueue } from './stageNamedQueue';
import { shuffled } from './shuffle';

export async function prepareSmartPlayback(
	session: Session,
	matches: PlayerTrack[],
	index: number,
	shuffle: boolean,
	signal: AbortSignal
): ReturnType<typeof stageNamedQueue> {
	signal.throwIfAborted();
	if (!Number.isInteger(index) || index < 0 || index >= matches.length)
		throw Error('Choose a matching track to play.');
	if (matches.length > maxSmartTracks)
		throw Error('This selection exceeds the smart playlist limit.');

	// Ranks identify occurrences even when a track appears more than once.
	const order = shuffle
		? (
				await shuffled(
					matches.map((track, rank) => ({ id: track.id, rank })),
					session
				)
			).map((entry) => entry.rank)
		: undefined;
	signal.throwIfAborted();
	const ordered = order ? order.map((rank) => matches[rank]) : matches;
	const selected = order ? 0 : index;
	const { serverUrl, token, userId } = session;
	const access = { serverUrl, token, userId };
	if (Capacitor.isNativePlatform() || ordered.length <= refillSize)
		return stageNamedQueue(access, ordered, selected, order, signal);

	const total = ordered.length;
	const offset = Math.floor(selected / refillSize) * refillSize;
	const start = Math.max(0, offset - 50);
	const loaded = Math.min(total, offset + refillSize);
	const continuation: LibraryContinuation = {
		smartSnapshot: crypto.randomUUID(),
		browserSmartShuffled: !!order,
		filters: {},
		after: loaded < total ? String(loaded) : null,
		loaded,
		total
	};
	const snapshot = playbackAddresses(ordered, access).map((track, i) => ({
		...track,
		smartIndex: order?.[i] ?? i
	}));
	attachBrowserSmartSnapshot(continuation, snapshot);
	const tracks = snapshot.slice(start, loaded);
	tracks.forEach(queueSizeCheck(serverUrl));
	return { tracks, index: selected - start, continuation };
}
