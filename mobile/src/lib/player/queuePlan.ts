import type { PlaybackBridge, PlayerTrack } from '../player';

type QueueInput = Parameters<PlaybackBridge['setQueue']>[0];

function uniqueIndices(values: number[], first: number, count: number) {
	if (!Array.isArray(values) || values.length > count - first) return false;
	const seen = new Set<number>();
	for (const i of values) {
		if (!Number.isInteger(i) || i < first || i >= count || seen.has(i)) return false;
		seen.add(i);
	}
	return true;
}

/** Reject bad cursors before staging files or replacing live playback. */
export function validateQueue(input: QueueInput) {
	const {
		tracks,
		index,
		positionSeconds = 0,
		savedOrder,
		savedUpNext,
		savedRepeat,
		placement
	} = input;
	if (!Number.isInteger(index) || index < 0 || index >= tracks.length)
		throw Error('Choose a track to play.');
	if (
		!Number.isFinite(positionSeconds) ||
		positionSeconds < 0 ||
		positionSeconds * 1000 > Number.MAX_SAFE_INTEGER
	)
		throw Error('Invalid playback position.');
	if (placement !== undefined && !['next', 'upNext', 'end'].includes(placement))
		throw Error('Unknown queue placement.');
	if (placement && (input.continuation || savedOrder || savedRepeat || savedUpNext))
		throw Error('Invalid queue placement.');
	if (
		savedRepeat !== undefined &&
		(!['off', 'one', 'all'].includes(savedRepeat) ||
			(input.continuation && !input.continuation.smartSnapshot))
	)
		throw Error('Invalid repeat mode.');
	if (
		savedOrder !== undefined &&
		(savedRepeat === undefined ||
			!uniqueIndices(savedOrder, 0, tracks.length) ||
			savedOrder.length !== tracks.length)
	)
		throw Error('Invalid saved queue order.');
	if (savedUpNext !== undefined && !uniqueIndices(savedUpNext, index + 1, tracks.length))
		throw Error('Invalid saved Up Next entries.');
}

/** Order and priority refer to occurrences, even if several entries share an ID. */
export function replacementQueue(input: QueueInput) {
	const tracks = input.tracks.map((track) => ({ ...track }));
	let original: PlayerTrack[] | undefined;
	if (input.savedOrder) {
		original = new Array<PlayerTrack>(tracks.length);
		for (const [i, rank] of input.savedOrder.entries()) original[rank] = tracks[i];
	}
	const pending =
		input.placement === 'next' || input.placement === 'upNext'
			? tracks.slice(input.index + 1)
			: input.savedUpNext?.map((i) => tracks[i]);
	return { tracks, original, upNext: new Set(pending) };
}
