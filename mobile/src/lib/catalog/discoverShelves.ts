import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import type { PlayerTrack } from '../player';
import { validLocalFileId } from '../offline/tracks';
import { cover, playerTrack, type Album } from './catalog';
import type { SoundBench } from './byEar';

type AlbumRef = components['schemas']['AlbumRef'];
export type ShelfRelease = {
	album: AlbumRef;
	reason?: string | null;
	secondary_kind?: string | null;
};
export type MixTrack = {
	title: string;
	artist_name: string;
	artist_mbid?: string | null;
	album: AlbumRef;
	local_track_id?: string | null;
	duration_seconds?: number | null;
	file_format?: string | null;
	recording_mbid?: string | null;
};
export type DailyMix = { id: string; name: string; tracks: MixTrack[]; yours: number; new: number };
type OwnAlbum = { album: AlbumRef; line: string };
export type StockContent =
	| { shape: 'new_releases'; new_releases: { releases: ShelfRelease[] } }
	| { shape: 'gaps'; gaps: { album: AlbumRef; held: AlbumRef[]; reason: string }[] }
	| { shape: 'own_shelves'; own_shelves: { played_a_lot: OwnAlbum[]; never_played: OwnAlbum[] } }
	| { shape: 'mixes'; mixes: DailyMix[] }
	| { shape: 'sound_bench'; sound_bench: SoundBench };

export function shelfAlbum(row: AlbumRef): Album {
	return {
		group: row.musicbrainz_id,
		localId: row.local_id,
		inLibrary: row.in_library ?? undefined,
		title: row.title,
		artist: row.artist_name ?? '',
		year: row.year,
		requested: row.requested,
		art: cover(row.musicbrainz_id, row.local_id)
	};
}

export function mixTrack(row: MixTrack): PlayerTrack | null {
	if (!validLocalFileId(row.local_track_id)) return null;
	const album = shelfAlbum(row.album);
	return {
		...playerTrack(
			row.local_track_id,
			row.title,
			row.artist_name,
			album.title,
			album.art,
			row.duration_seconds
		),
		albumId: album.localId ?? undefined,
		releaseGroupMbid: album.group ?? undefined,
		artistMbid: row.artist_mbid ?? undefined,
		recordingMbid: row.recording_mbid ?? undefined,
		format: row.file_format ?? undefined
	};
}
