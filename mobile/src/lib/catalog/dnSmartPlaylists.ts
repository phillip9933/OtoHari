import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { DnError, getJson, mutateJson, postJson, type Session } from '../connection';
import { validLocalFileId } from '../offline/tracks';
import type { PlayerTrack } from '../player';
import { localSong } from './catalog';
import { maxSmartTracks } from './smartRules';

type Track = components['schemas']['TrackView'];
export interface DnSmartPlaylist {
	id: string;
	name: string;
	min_rating: number;
}
const endpoint = '/api/v3/smart-playlists';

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

export async function saveDnSmartPlaylist(
	session: Session,
	name: string,
	minRating: number,
	id?: string
) {
	const input = { name: name.trim(), min_rating: minRating };
	if (id) await mutateJson(session, endpoint + '/' + encodeURIComponent(id), 'PUT', input);
	else await postJson(session, endpoint, input);
	window.dispatchEvent(new Event('dn-playlists-updated'));
}

export async function deleteDnSmartPlaylist(session: Session, id: string) {
	await mutateJson(session, endpoint + '/' + encodeURIComponent(id), 'DELETE');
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
