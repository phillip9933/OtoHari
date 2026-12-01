import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { DnError, getJson, type Session } from '../connection';
import { uiText, tr } from '../i18n';
import type { PlayerTrack } from '../player';
import { albumTracks, localAlbum, path, type Album } from './catalog';

type Copy = components['schemas']['AlbumView'] & {
	edition_label?: string | null;
	sample_track_title?: string | null;
};
export type CopyPicker = {
	current: string;
	label: string;
	items: { id: string; album: Album; label: string }[];
};

function copyLabel(copy: Copy) {
	const count = copy.track_count;
	return [
		copy.edition_label?.trim() || copy.year || '',
		copy.format?.toUpperCase(),
		count.toLocaleString() + ' ' + uiText(count === 1 ? 'track' : 'tracks'),
		copy.sample_track_title?.trim()
	]
		.filter(Boolean)
		.join(' · ');
}

function detail(session: Session, id: string, signal: AbortSignal) {
	return getJson<Copy>(session, path('/api/v3/library/albums/{id}', { id }), signal);
}

export async function albumCopies(
	session: Session,
	album: Album,
	tracks: PlayerTrack[],
	signal: AbortSignal
): Promise<CopyPicker | undefined> {
	const id = album.localId || tracks[0]?.albumId;
	const group = album.group || tracks[0]?.releaseGroupMbid;
	if (!id || !group) return;

	let siblings: Copy[];
	try {
		const result = await getJson<{ items: Copy[] }>(
			session,
			path('/api/v3/library/albums/{id}/copies', { id }),
			signal
		);
		siblings = result.items;
	} catch (error) {
		if (!(error instanceof DnError && error.status === 404 && !tracks.length)) throw error;
		// A pin can retain a local ID after DN merges or prunes that copy.
		const fallback = await albumTracks(
			session,
			{ ...album, group, localId: undefined, release: null },
			signal
		);
		const replacement = fallback[0]?.albumId;
		if (!replacement || replacement === id) return;
		siblings = [await detail(session, replacement, signal)];
	}

	const items = siblings
		.filter((copy) => copy.id !== id && copy.track_count > 0)
		.map((copy) => ({ id: copy.id, album: localAlbum(copy), label: copyLabel(copy) }));
	if (!items.length) return;

	let label = tracks.length
		? tr('Current copy', '現在のコピー')
		: tr('Unavailable copy', '再生できないコピー');
	if (tracks.length) {
		try {
			label = copyLabel(await detail(session, id, signal));
		} catch {
			signal.throwIfAborted();
		}
	}
	return { current: id, label, items };
}
