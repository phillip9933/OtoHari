import { safeApiPath } from './apiPath';
import { Capacitor } from '@capacitor/core';
import { get, writable } from 'svelte/store';
import { streamAddress, streamProfiles, original, type Profiles } from './player/streaming';
import type { LibraryContinuation, LibraryWindowStatus } from './player/libraryWindow';
import { browserPlayer } from './player/browser';
import type { EqualizerBridge } from './player/equalizer';
import { nativePlayer as native, withSmartQueueStage } from './player/native';
import { tr } from './i18n';
import { stageNamedQueue } from './player/stageNamedQueue';
import { validateQueue } from './player/queuePlan';

export interface PlayerTrack {
	/** Original occurrence in a smart playback snapshot, independent of duplicate song IDs. */
	smartIndex?: number;
	id: string;
	title: string;
	artist: string;
	album: string;
	streamUrl: string;
	artworkUrl?: string;
	duration?: number;
	albumId?: string;
	artistId?: string;
	artistMbid?: string;
	recordingMbid?: string;
	releaseGroupMbid?: string;
	replayGainTrackDb?: number;
	replayGainAlbumDb?: number;
	replayGainTrackPeak?: number;
	replayGainAlbumPeak?: number;
	albumArtist?: string;
	albumArtistId?: string;
	genre?: string;
	year?: number;
	trackNumber?: number;
	discNumber?: number;
	dateAdded?: number;
	favorite?: boolean;
	format?: string;
	sourceSampleRate?: number;
	sourceBitDepth?: number;
	sourceBitrate?: number;
	rating?: number;
}

export interface PlayerAccess {
	userId?: string;
	serverUrl: string;
	token: string;
}

export type QueuePlacement = 'next' | 'upNext' | 'end';
export const supportsUpNext = Capacitor.getPlatform() !== 'ios';
export function placementMessage(placement: QueuePlacement) {
	if (placement === 'upNext') return tr('Added to Up Next.', '次の再生リストに追加しました。');
	return placement === 'next'
		? tr('Added to play next.', '次に再生する曲に追加しました。')
		: tr('Added to queue.', 'キューに追加しました。');
}
export type RepeatMode = 'off' | 'all' | 'one';

export type SleepTimerState =
	| { mode: 'minutes'; endsAt: number; finishTrack?: boolean }
	| { mode: 'track'; remaining?: number };

/** Measurements for the audio representation the player actually opened. */
export type PlaybackFormat = {
	format: string;
	sampleRate?: number;
	bitDepth?: number;
	bitrate?: number;
	channels?: number;
};
export type PlaybackDelivery = {
	mime?: string;
	source: 'network' | 'device' | 'cached' | 'downloaded' | 'automatic';
	network?: 'wifi' | 'cellular' | 'unknown' | 'offline';
	profile?: 'wifi' | 'cellular';
	requestedFormat?: string;
	requestedRate?: number;
	response?: 'original' | 'fallback' | 'converted';
};

export interface PlayerState {
	/** Buffered or cached portions of the current track, in seconds. */
	bufferedRanges?: readonly { start: number; end: number }[];
	queueVersion?: string;
	queueServer?: string;
	savedQueueSource?: {
		snapshot: string;
		loaded: number;
		total: number;
		order?: string;
		shuffled: boolean;
	};
	queueUser?: string;
	shuffleOrder?: number[];
	upNext?: number[];
	shuffled?: boolean;
	hasPreviousQueue?: boolean;
	autoplay?: boolean;
	autoplayProblem?: string;
	libraryWindow?: LibraryWindowStatus | null;
	sleepTimer?: SleepTimerState | null;
	quality?: PlaybackFormat | null;
	delivery?: PlaybackDelivery;
	repeat: RepeatMode;
	tracks: PlayerTrack[];
	index: number;
	playing: boolean;
	position: number;
	duration: number;
	error: string | null;
}

export type PlayerAction =
	| 'toggle'
	| 'seek'
	| 'skipTo'
	| 'next'
	| 'previous'
	| 'clear'
	| 'move'
	| 'prioritize'
	| 'remove'
	| 'clearUpcoming'
	| 'shuffleUpcoming'
	| 'restorePreviousQueue'
	| 'setPlaying'
	| 'setAutoplay'
	| 'retryAutoplay'
	| 'cycleRepeat'
	| 'setSleepMinutes'
	| 'sleepAfterTrack'
	| 'cancelSleepTimer'
	| 'retryLibraryWindow';
type PlayerPoll = Omit<PlayerState, 'tracks'> & { tracks?: PlayerTrack[] };
export interface PlaybackBridge {
	playbackVolume(options: {
		volume?: number;
		route?: string;
	}): Promise<{ volume: number; adjustable: boolean; route?: string }>;
	autoplaySetting(
		options: Pick<PlayerAccess, 'serverUrl' | 'userId'> & { enabled?: boolean }
	): Promise<{ enabled: boolean }>;
	setQueue(
		options: PlayerAccess & {
			tracks: PlayerTrack[];
			index: number;
			placement?: QueuePlacement;
			savedOrder?: number[];
			savedRepeat?: RepeatMode;
			savedUpNext?: number[];
			positionSeconds?: number;
			playing?: boolean;
			profiles?: Profiles;
			continuation?: LibraryContinuation;
		}
	): Promise<PlayerState>;
	command(options: { action: PlayerAction; value?: number; to?: number }): Promise<PlayerState>;
	getState(): Promise<PlayerState>;
	getState(options: { knownQueue?: string }): Promise<PlayerPoll>;
}

const empty: PlayerState = {
	repeat: 'off',
	tracks: [],
	index: -1,
	playing: false,
	position: 0,
	duration: 0,
	error: null
};
export const nativeEqualizer: EqualizerBridge = native;
const backend: PlaybackBridge = Capacitor.isNativePlatform() ? native : browserPlayer(publish);
let latest = empty;
let polling = false;
let pendingActions = 0;
let sequence = 0,
	queueRevision = 0;
const queueEdits = new Set<PlayerAction>([
	'clear',
	'move',
	'prioritize',
	'remove',
	'clearUpcoming',
	'shuffleUpcoming',
	'restorePreviousQueue'
]);
const state = writable(empty, () => {
	const timer = setInterval(() => {
		if (!document.hidden) void refresh();
	}, 1000);
	document.addEventListener('visibilitychange', refresh);
	void refresh();
	return () => {
		clearInterval(timer);
		document.removeEventListener('visibilitychange', refresh);
	};
});

type QueueName = { id: string; name: string };
const named = writable<QueueName | undefined>();
export const activeQueueName = { subscribe: named.subscribe };
function labelQueue(queue?: QueueName) {
	named.set(queue);
}

function publish(next: PlayerState) {
	latest = next;
	state.set(next);
}

function reportPlayback(error: unknown) {
	state.update((value) => ({
		...value,
		error: error instanceof Error ? error.message : 'Playback failed.'
	}));
}

async function update(operation: () => Promise<PlayerState>, accepted?: () => void) {
	const ticket = ++sequence;
	pendingActions++;
	try {
		const next = await operation();
		if (ticket === sequence) {
			accepted?.();
			publish(next);
		}
	} catch (error) {
		if (ticket === sequence) reportPlayback(error);
		throw error;
	} finally {
		pendingActions--;
	}
}

async function refresh() {
	if (document.hidden || polling || pendingActions) return;
	polling = true;
	const ticket = sequence;
	const previous = latest;
	try {
		const next = await backend.getState({ knownQueue: previous.queueVersion });
		if (ticket !== sequence) return;
		if (next.tracks) {
			publish({ ...next, tracks: next.tracks });
		} else if (next.queueVersion && next.queueVersion === previous.queueVersion) {
			// Native players omit all three queue-sized arrays for an unchanged revision.
			publish({
				...next,
				tracks: previous.tracks,
				upNext: previous.upNext,
				libraryWindow: next.libraryWindow
					? { ...next.libraryWindow, extras: previous.libraryWindow?.extras }
					: next.libraryWindow
			});
		} else {
			// Recover in case a restarted service returns a delta for a different queue.
			const full = await backend.getState();
			if (ticket === sequence) publish(full);
		}
	} catch (error) {
		if (ticket === sequence) reportPlayback(error);
	} finally {
		polling = false;
	}
}

function command(action: PlayerAction, value?: number, to?: number) {
	if (queueEdits.has(action)) queueRevision++;
	window.dispatchEvent(new Event('dn-playback-intent'));
	return update(
		() => backend.command({ action, value, to }),
		action === 'clear' || action === 'restorePreviousQueue' ? () => labelQueue() : undefined
	);
}

// Capture occurrence order separately from the changing transport position and active track.
export function queueOrder(state: PlayerState) {
	return JSON.stringify([
		queueRevision,
		state.libraryWindow?.offset ?? null,
		state.tracks.map((track) => [track.id, track.streamUrl, track.title, track.artist, track.album])
	]);
}

async function editOccurrence(
	action: 'move' | 'prioritize',
	from: number,
	to?: number,
	expected?: string
) {
	if (expected === undefined) return command(action, from, to);
	let moved = false;
	await update(async () => {
		const current = await backend.getState();
		if (queueOrder(current) !== expected) return current;
		queueRevision++;
		window.dispatchEvent(new Event('dn-playback-intent'));
		const next = await backend.command({ action, value: from, to });
		moved = true;
		return next;
	});
	if (!moved) throw Error('The play queue changed. Choose the track again.');
}

function mediaUrl(base: URL, address: string, prefix: string) {
	const url = new URL(address.replace(/^\/(?!\/)/, ''), base);
	if (
		!safeApiPath(address) ||
		url.origin !== base.origin ||
		url.username ||
		url.password ||
		!url.pathname.startsWith(base.pathname + prefix)
	) {
		throw new Error('The media address is outside this DroppedNeedle library.');
	}
	return url.href;
}

export function playbackAddresses(tracks: PlayerTrack[], access: PlayerAccess) {
	const base = new URL(access.serverUrl);
	if (
		(base.protocol !== 'https:' && base.protocol !== 'http:') ||
		!access.token ||
		base.username ||
		base.password ||
		base.search ||
		base.hash
	) {
		throw new Error('Connect to DroppedNeedle before starting playback.');
	}
	base.pathname = base.pathname.replace(/\/?$/, '/');
	return tracks.map((track) => ({
		...track,
		streamUrl: streamAddress(mediaUrl(base, track.streamUrl, 'api/v3/stream/local/'), original),
		artworkUrl: track.artworkUrl ? mediaUrl(base, track.artworkUrl, 'api/v3/') : undefined
	}));
}

async function submitTracks(
	tracks: PlayerTrack[],
	index: number,
	access: PlayerAccess,
	placement?: QueuePlacement,
	continuation?: LibraryContinuation,
	start?: {
		positionSeconds: number;
		playing: boolean;
		savedOrder?: number[];
		savedRepeat?: RepeatMode;
		savedUpNext?: number[];
	},
	name?: QueueName
) {
	return withSmartQueueStage(continuation?.smartSnapshot, async () => {
		validateQueue({ ...access, tracks, index, placement, continuation, ...start });
		const profiles = streamProfiles(access);
		const queue = playbackAddresses(tracks, access);
		window.dispatchEvent(new Event('dn-playback-intent'));
		queueRevision++;
		return update(() =>
			backend.setQueue({
				...access,
				tracks: queue,
				index,
				placement,
				profiles,
				continuation,
				...start
			}),
			placement ? undefined : () => labelQueue(name)
		);
	});
}

export const player = {
	async restore(access: PlayerAccess) {
		labelQueue();
		if (Capacitor.getPlatform() === 'android') {
			await update(() =>
				native.restore({
					serverUrl: access.serverUrl,
					token: access.token,
					userId: access.userId,
					profiles: streamProfiles(access)
				})
			);
		}
	},
	subscribe: state.subscribe,
	setQueue: (
		tracks: PlayerTrack[],
		index: number,
		access: PlayerAccess,
		continuation?: LibraryContinuation,
		order?: number[]
	) =>
		submitTracks(
			tracks,
			index,
			access,
			undefined,
			continuation,
			order
				? { positionSeconds: 0, playing: true, savedOrder: order, savedRepeat: get(state).repeat }
				: undefined
		),
	namedQueueState: () => backend.getState(),
	queueRevision: () => queueRevision,
	nameQueue: (queue: QueueName, expected: number) => {
		if (expected === queueRevision) labelQueue(queue);
	},
	updateQueueName: (id: string, name?: string) =>
		named.update((queue) => queue?.id === id ? (name ? { id, name } : undefined) : queue),
	restoreNamedQueue: async (
		tracks: PlayerTrack[],
		index: number,
		positionSeconds: number,
		savedRepeat: RepeatMode,
		savedOrder: number[] | undefined,
		access: PlayerAccess,
		signal: AbortSignal,
		savedUpNext?: number[],
		name?: QueueName
	) => {
		validateQueue({ ...access, tracks, index, savedOrder, savedUpNext, savedRepeat, positionSeconds });
		const initial = queueRevision;
		const batch = await stageNamedQueue(
			access,
			tracks,
			index,
			savedOrder,
			signal,
			!!savedUpNext?.length
		);
		// Check and submit in the same turn so a new queue can't slip between them.
		if (initial !== queueRevision || signal.aborted) {
			return withSmartQueueStage(batch.continuation?.smartSnapshot, async () => {
				signal.throwIfAborted();
				throw Error(tr('The queue changed during restore.', '復元中にキューが変更されました。'));
			});
		}
		return submitTracks(batch.tracks, batch.index, access, undefined, batch.continuation, {
			positionSeconds,
			playing: false,
			savedRepeat,
			savedUpNext,
			savedOrder: batch.order
		}, name);
	},
	resumeQueue: (
		tracks: PlayerTrack[],
		index: number,
		positionSeconds: number,
		playing: boolean,
		access: PlayerAccess
	) => {
		if (Capacitor.getPlatform() === 'ios')
			throw Error('Device playback transfer is unavailable on iOS.');
		if (!Number.isFinite(positionSeconds) || positionSeconds < 0)
			throw Error('Invalid playback position.');
		return submitTracks(tracks, index, access, undefined, undefined, { positionSeconds, playing });
	},
	autoplaySetting: (access: PlayerAccess, enabled?: boolean) =>
		backend.autoplaySetting({ serverUrl: access.serverUrl, userId: access.userId, enabled }),
	volume: (volume?: number, route?: string) =>
		backend.playbackVolume(volume === undefined ? {} : { volume, route }),
	setPlaying: (playing: boolean) => command('setPlaying', Number(playing)),
	restorePreviousQueue: () => command('restorePreviousQueue'),
	setAutoplay: (enabled: boolean) => command('setAutoplay', Number(enabled)),
	retryAutoplay: () => command('retryAutoplay'),
	enqueue: (tracks: PlayerTrack[], access: PlayerAccess, placement: QueuePlacement = 'end') =>
		submitTracks(tracks, 0, access, placement),
	move: (from: number, to: number, expected?: string) => editOccurrence('move', from, to, expected),
	prioritize: (index: number, expected?: string) =>
		editOccurrence('prioritize', index, undefined, expected),
	remove: (index: number) => command('remove', index),
	shuffleUpcoming: () => command('shuffleUpcoming'),
	clearUpcoming: () => command('clearUpcoming'),
	cycleRepeat: () => command('cycleRepeat'),
	setSleepMinutes: (minutes: number, finishTrack = false) =>
		command('setSleepMinutes', minutes, finishTrack ? 1 : 0),
	sleepAfterTrack: (count = 1) => command('sleepAfterTrack', count),
	cancelSleepTimer: () => command('cancelSleepTimer'),
	retryLibraryWindow: () => command('retryLibraryWindow'),
	toggle: () => command('toggle'),
	seek: (seconds: number) => command('seek', seconds),
	skipTo: (index: number) => command('skipTo', index),
	next: () => command('next'),
	previous: () => command('previous'),
	clear: () => command('clear')
};
