import { Capacitor } from '@capacitor/core';
import { playbackAddresses, type PlayerAccess, type PlayerTrack } from '../player';
import { queueSizeCheck } from '../catalog/libraryQueue';
import type { LibraryContinuation } from './libraryWindow';
import { nativePlayer, withSmartQueueStage } from './native';

const pageSize = 100;
type Batch = {
	tracks: PlayerTrack[];
	index: number;
	order?: number[];
	continuation?: LibraryContinuation;
};

function pack(order: number[]) {
	const bytes = new Uint8Array(2 * order.length);
	order.forEach((n, i) => {
		bytes[i * 2] = n >> 8;
		bytes[i * 2 + 1] = n & 255;
	});
	return btoa(String.fromCharCode(...bytes));
}

/** Stage an immutable native snapshot before switching the live player to its first window. */
export async function stageNamedQueue(
	access: PlayerAccess,
	tracks: PlayerTrack[],
	index: number,
	order: number[] | undefined,
	signal: AbortSignal,
	keepPriority = false
): Promise<Batch> {
	// Up Next belongs to occurrences in a fully loaded queue. Keep them together under the normal bridge limits.
	if (!Capacitor.isNativePlatform() || tracks.length <= pageSize || keepPriority) {
		if (Capacitor.isNativePlatform()) tracks.forEach(queueSizeCheck(access.serverUrl));
		return { tracks, index, order };
	}
	const source = new Array<PlayerTrack>(tracks.length);
	tracks.forEach((t, i) => {
		source[order?.[i] ?? i] = t;
	});
	const snapshot = crypto.randomUUID(),
		total = tracks.length;
	return withSmartQueueStage(access, snapshot, async () => {
		const encode = new TextEncoder();
		for (let start = 0; start < total; start += pageSize) {
			signal.throwIfAborted();
			const page = playbackAddresses(source.slice(start, start + pageSize), access);
			if (encode.encode(JSON.stringify(page)).length > 512 * 1024)
				throw Error('The track details exceed the saved queue page size.');
			await nativePlayer.storeSmartPage({ ...access, snapshot, start, total, tracks: page });
		}
		signal.throwIfAborted();
		const start = Math.max(0, index - 25),
			loaded = Math.min(total, index + 26);
		const window = tracks.slice(start, loaded);
		window.forEach(queueSizeCheck(access.serverUrl));
		return {
			tracks: window,
			index: index - start,
			continuation: {
				smartSnapshot: snapshot,
				smartOrder: order ? pack(order) : undefined,
				smartShuffled: !!order,
				filters: {},
				loaded,
				total,
				after: loaded < total ? String(loaded) : null
			}
		};
	});
}
