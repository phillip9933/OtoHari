import { cover, playerTrack } from '../catalog/catalog';
import type { Session } from '../connection';
import { tr } from '../i18n';
import { player, type PlayerTrack, type PlayerState } from '../player';
import { nativePlayer } from './native';
import {
	validId,
	uuid,
	validSnapshot,
	permutation,
	type SavedQueue,
	type Snapshot
} from './savedQueueModel';

export async function makeSavedQueue(
	account: Session,
	state: PlayerState,
	name: string,
	signal: AbortSignal
): Promise<SavedQueue> {
	if (
		!account.userId ||
		account.userId !== state.queueUser ||
		account.serverUrl.replace(/\/+$/, '') !== state.queueServer?.replace(/\/+$/, '')
	)
		throw Error(
			tr(
				'Play music from this account before saving its queue.',
				'このアカウントの曲を再生してからキューを保存してください。'
			)
		);
	const tracks: PlayerTrack[] = [];
	let snapshot: Snapshot;
	if (state.savedQueueSource) snapshot = await sourceSnapshot(account, state, signal, tracks);
	else {
		snapshot = memorySnapshot(state);
		tracks.push(...state.tracks);
	}
	if (!validSnapshot(snapshot))
		throw Error(
			tr(
				'Choose a queue of up to 10,000 local library tracks.',
				'ライブラリの曲を10,000曲以内で選んでください。'
			)
		);
	return {
		id: crypto.randomUUID(),
		name: name.trim(),
		snapshot,
		tracks: [...new Map(tracks.map((t) => [t.id, localTrack(t)])).values()]
	};
}
function memorySnapshot(state: PlayerState): Snapshot {
	if (state.libraryWindow && (state.libraryWindow.more || state.libraryWindow.offset > 0))
		throw Error(
			tr(
				'Only part of this library queue is loaded. Save a fully loaded queue.',
				'ライブラリキューの一部のみが読み込まれています。全曲読み込み済みのキューを保存してください。'
			)
		);
	const ranks = state.shuffled ? state.shuffleOrder : undefined;
	if (state.shuffled && !permutation(ranks, state.tracks.length))
		throw Error(
			tr(
				'Turn shuffle off before saving this queue.',
				'このキューを保存する前にシャッフルをオフにしてください。'
			)
		);
	const ids = new Array<string>(state.tracks.length);
	state.tracks.forEach((track, i) => {
		ids[ranks?.[i] ?? i] = track.id;
	});
	return {
		track_ids: ids,
		cursor: ranks?.[state.index] ?? state.index,
		position_ms: Math.round(state.position * 1000),
		shuffle_order: ranks ?? null,
		up_next: state.upNext?.length ? state.upNext.map((i) => ranks?.[i] ?? i) : undefined,
		repeat: state.repeat
	};
}
// Persist catalog metadata only. Stream addresses are rebuilt for the current account on restore.
function localTrack(t: PlayerTrack): PlayerTrack {
	return {
		...playerTrack(
			t.id,
			t.title,
			t.artist,
			t.album,
			cover(t.releaseGroupMbid, t.albumId, false, !!t.artworkUrl),
			t.duration
		),
		artistId: t.artistId,
		albumId: t.albumId,
		genre: t.genre,
		format: t.format,
		releaseGroupMbid: t.releaseGroupMbid,
		artistMbid: t.artistMbid,
		recordingMbid: t.recordingMbid,
		albumArtist: t.albumArtist,
		albumArtistId: t.albumArtistId,
		trackNumber: t.trackNumber,
		discNumber: t.discNumber,
		sourceSampleRate: t.sourceSampleRate,
		sourceBitDepth: t.sourceBitDepth,
		sourceBitrate: t.sourceBitrate,
		replayGainTrackDb: t.replayGainTrackDb,
		replayGainAlbumDb: t.replayGainAlbumDb,
		replayGainTrackPeak: t.replayGainTrackPeak,
		replayGainAlbumPeak: t.replayGainAlbumPeak,
		year: t.year
	};
}
async function sourceSnapshot(
	account: Session,
	state: PlayerState,
	signal: AbortSignal,
	tracks: PlayerTrack[]
): Promise<Snapshot> {
	const source = state.savedQueueSource!;
	const changed = () =>
		Error(
			tr(
				'The queue changed. Try saving it again.',
				'キューが変更されました。もう一度保存してください。'
			)
		);
	if (
		!state.queueVersion ||
		!uuid(source.snapshot) ||
		!Number.isInteger(source.total) ||
		source.total < 1 ||
		source.total > 10000 ||
		!Number.isInteger(source.loaded) ||
		source.loaded > source.total ||
		source.loaded < state.tracks.length ||
		state.upNext?.length ||
		state.libraryWindow?.extras?.length
	)
		throw changed();
	let ranks: number[] | undefined;
	if (source.order) {
		const bytes = atob(source.order);
		if (bytes.length !== source.total * 2) throw changed();
		ranks = Array.from(
			{ length: source.total },
			(_, i) => bytes.charCodeAt(i * 2) * 256 + bytes.charCodeAt(i * 2 + 1)
		);
		if (!permutation(ranks, source.total)) throw changed();
	}
	if (source.shuffled && !ranks) throw changed();
	const offset = source.loaded - state.tracks.length;
	if (!state.tracks.every((t, i) => t.smartIndex === (ranks?.[offset + i] ?? offset + i)))
		throw changed();
	const ids: string[] = [];
	while (ids.length < source.total) {
		signal.throwIfAborted();
		const page = await nativePlayer.readSmartQueuePage({
			...account,
			snapshot: source.snapshot,
			start: ids.length,
			total: source.total
		});
		if (
			!Array.isArray(page.tracks) ||
			page.tracks.length !== Math.min(100, source.total - ids.length) ||
			!page.tracks.every((t) => t && validId(t.id))
		)
			throw changed();
		ids.push(...page.tracks.map((t) => t.id));
		tracks.push(...page.tracks);
	}
	const live = await player.namedQueueState();
	signal.throwIfAborted();
	if (
		live.queueVersion !== state.queueVersion ||
		live.queueUser !== state.queueUser ||
		live.queueServer !== state.queueServer ||
		live.savedQueueSource?.snapshot !== source.snapshot ||
		!state.tracks.every((t) => ids[t.smartIndex!] === t.id)
	)
		throw changed();
	const position = offset + state.index;
	return {
		track_ids: !source.shuffled && ranks ? ranks.map((i) => ids[i]) : ids,
		cursor: source.shuffled ? ranks![position] : position,
		position_ms: Math.round(state.position * 1000),
		repeat: state.repeat,
		shuffle_order: source.shuffled ? ranks! : null
	};
}
