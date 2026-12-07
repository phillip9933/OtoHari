import type { PlayerTrack, RepeatMode } from '../player';

export const validId = (id: unknown): id is string =>
	typeof id === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(id);
export const uuid = (id: unknown): id is string =>
	typeof id === 'string' && /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(id);
export const permutation = (ranks: unknown, size: number): ranks is number[] =>
	Array.isArray(ranks) &&
	ranks.length === size &&
	new Set(ranks).size === size &&
	ranks.every((i) => Number.isInteger(i) && i >= 0 && i < size);
export const repeatMode = (v: unknown) => v === 'off' || v === 'one' || v === 'all';

export interface Snapshot {
	track_ids: string[];
	cursor: number;
	position_ms: number;
	shuffle_order: number[] | null;
	up_next?: number[];
	repeat: RepeatMode;
}
export interface SavedQueue {
	id: string;
	name: string;
	snapshot: Snapshot;
	tracks: PlayerTrack[];
}
export function validSnapshot(s: Snapshot) {
	return (
		!!s &&
		Array.isArray(s.track_ids) &&
		s.track_ids.length > 0 &&
		s.track_ids.length <= 10000 &&
		s.track_ids.every(validId) &&
		Number.isInteger(s.cursor) &&
		s.cursor >= 0 &&
		s.cursor < s.track_ids.length &&
		Number.isSafeInteger(s.position_ms) &&
		s.position_ms >= 0 &&
		s.position_ms <= 604800000 &&
		repeatMode(s.repeat) &&
		(s.up_next === undefined ||
			(Array.isArray(s.up_next) &&
				s.up_next.length <= s.track_ids.length &&
				s.up_next.every((i) => Number.isInteger(i) && i >= 0 && i < s.track_ids.length))) &&
		(s.shuffle_order === null || permutation(s.shuffle_order, s.track_ids.length))
	);
}
