import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { DnError, getJson, mutateJson, postJson, type Session } from '../connection';
import { validLocalFileId } from '../offline/tracks';
import type { PlayerTrack } from '../player';
import { localSong } from './catalog';
import { uiText } from '../i18n';
import { maxSmartTracks, type RuleGroup } from './smartRules';

type Track = components['schemas']['TrackView'];
export interface DnSmartPlaylist {
	id: string;
	name: string;
	min_rating: number;
}
const endpoint = '/api/v3/smart-playlists';

// DN 3.4 can round-trip one inclusive threshold. Keep unsupported rule trees intact.
export function dnRatingRule(rules: RuleGroup): number | undefined {
	if (rules.rules.length !== 1) return;
	const rule = rules.rules[0];
	if (!('field' in rule) || rule.field !== 'rating' || typeof rule.value !== 'number') return;
	if (rule.op !== 'atLeast' && !(rule.op === 'is' && rule.value === 5)) return;
	if (Number.isInteger(rule.value) && rule.value >= 1 && rule.value <= 5) return rule.value;
}

export function deviceRatingRule(minRating: number): RuleGroup {
	return { match: 'all', rules: [{ field: 'rating', op: 'atLeast', value: minRating }] };
}

export async function dnSmartPlaylists(session: Session, signal: AbortSignal) {
	try {
		const rows = await getJson<DnSmartPlaylist[]>(session, endpoint, signal);
		return rows.filter(
			(row) =>
				row &&
				validLocalFileId(row.id) &&
				typeof row.name === 'string' &&
				Number.isInteger(row.min_rating) &&
				row.min_rating >= 1 &&
				row.min_rating <= 5
		);
	} catch (error) {
		if (error instanceof DnError && [404, 405, 501].includes(error.status)) return null;
		throw error;
	}
}

function playlistChanged(): never {
	window.dispatchEvent(new Event('dn-playlists-updated'));
	throw Error(uiText('This playlist changed. Reopen it before saving your edits.'));
}

async function readBeforeEdit(session: Session, id: string) {
	const url = endpoint + '/' + encodeURIComponent(id);
	const current = await getJson<DnSmartPlaylist>(session, url);
	// The API replaces a definition. Never send only a rating over a newer rule schema.
	if (
		current.id !== id ||
		Object.keys(current).some((key) => !['id', 'name', 'min_rating'].includes(key))
	)
		throw Error(uiText('This playlist has changed. Reopen it in DroppedNeedle.'));
	return { url, current };
}

export async function saveDnSmartPlaylist(
	session: Session,
	name: string,
	minRating: number,
	original?: DnSmartPlaylist
) {
	const input = { name: name.trim(), min_rating: minRating };
	if (original) {
		const { url, current } = await readBeforeEdit(session, original.id);
		const renamed = input.name !== original.name;
		const rerated = minRating !== original.min_rating;
		if (
			(renamed && current.name !== original.name && current.name !== input.name) ||
			(rerated && current.min_rating !== original.min_rating && current.min_rating !== minRating)
		)
			playlistChanged();
		if (renamed || rerated)
			await mutateJson(session, url, 'PUT', {
				name: renamed ? input.name : current.name,
				min_rating: rerated ? minRating : current.min_rating
			});
	} else await postJson(session, endpoint, input);
	window.dispatchEvent(new Event('dn-playlists-updated'));
}

export async function deleteDnSmartPlaylist(session: Session, original: DnSmartPlaylist) {
	const { url, current } = await readBeforeEdit(session, original.id);
	if (current.name !== original.name || current.min_rating !== original.min_rating)
		playlistChanged();
	await mutateJson(session, url, 'DELETE');
	window.dispatchEvent(new Event('dn-playlists-updated'));
}

export async function dnSmartTracks(
	session: Session,
	id: string,
	signal: AbortSignal,
	onPage?: (page: PlayerTrack[]) => void
) {
	const tracks: PlayerTrack[] = [];
	const cursors = new Set<string>(),
		ids = new Set<string>();
	let cursor: string | null = null;
	do {
		signal.throwIfAborted();
		const params = new URLSearchParams({ limit: '200' });
		if (cursor) params.set('cursor', cursor);
		const page: { items: Track[]; next_cursor?: string | null } = await getJson(
			session,
			endpoint + '/' + encodeURIComponent(id) + '/tracks?' + params,
			signal
		);
		signal.throwIfAborted();
		const batch = page.items.map((row) => {
			if (!validLocalFileId(row.id) || ids.has(row.id))
				throw Error('The track list changed while loading. Try again.');
			ids.add(row.id);
			return localSong(row);
		});
		cursor = page.next_cursor ?? null;
		if (cursor && (!batch.length || cursors.has(cursor)))
			throw Error('The track list changed while loading. Try again.');
		if (tracks.length + batch.length > maxSmartTracks)
			throw Error('This playlist exceeds the mobile limit of 10,000 tracks.');
		if (cursor) cursors.add(cursor);
		tracks.push(...batch);
		onPage?.(batch);
	} while (cursor);
	return tracks;
}
