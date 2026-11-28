import type { Session } from '../connection';
import type { PlayerTrack } from '../player';
import { maxSmartTracks } from '../catalog/smartRules';
import { stageNamedQueue } from './stageNamedQueue';
import { shuffled } from './shuffle';

export async function prepareSmartPlayback(
	session: Session,
	matches: PlayerTrack[],
	index: number,
	shuffle: boolean,
	signal: AbortSignal
) {
	signal.throwIfAborted();
	if (!Number.isInteger(index) || index < 0 || index >= matches.length)
		throw Error('Choose a matching track to play.');
	if (matches.length > maxSmartTracks)
		throw Error('This selection exceeds the smart playlist limit.');
	if (!shuffle) return stageNamedQueue(session, matches, index, undefined, signal);
	const entries = await shuffled(
		matches.map((track, rank) => ({ id: track.id, rank })),
		session
	);
	signal.throwIfAborted();
	const order = entries.map((entry) => entry.rank);
	return stageNamedQueue(
		session,
		order.map((rank) => matches[rank]),
		0,
		order,
		signal
	);
}
