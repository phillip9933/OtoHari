import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import type { PlayerTrack } from '../player';

type TrackList = components['schemas']['AlbumTracksInfo'] & {
	video_discs?: { disc_number: number }[];
};

// Match DN's is_video_format exactly. DVD-Audio is an audio medium.
const videoFormats = new Set([
	'dvd',
	'dvd-video',
	'blu-ray',
	'hd-dvd',
	'hdv',
	'vhs',
	'betamax',
	'video cd',
	'video-cd',
	'vcd',
	'svcd',
	'laserdisc'
]);
const normalize = (title: string) =>
	title.normalize('NFKC').trim().replace(/\s+/g, ' ').toLowerCase();

/** Keep edition metadata out of the playable queue, even when the library is filtered. */
export function editionSongs(list: TrackList, owned: PlayerTrack[]) {
	const video = new Set(list.video_discs?.map((disc) => disc.disc_number));
	const ids = new Set(owned.map((track) => track.recordingMbid?.toLowerCase()).filter(Boolean));
	const untagged = new Set(
		owned.filter((track) => !track.recordingMbid).map((track) => normalize(track.title))
	);
	const titles = new Set(owned.map((track) => normalize(track.title)));
	const slots = new Set<string>();
	return list.tracks.filter((track) => {
		if (
			video.has(track.disc_number) ||
			videoFormats.has(track.media_format?.trim().toLowerCase() ?? '')
		)
			return false;
		const slot = track.disc_number + ':' + track.position;
		if (slots.has(slot)) return false;
		slots.add(slot);
		// Distinct recordings can have the same title. Only use titles when an ID is missing.
		const id = track.recording_id?.toLowerCase();
		if (!id) return !titles.has(normalize(track.title));
		if (ids.has(id) || untagged.has(normalize(track.title))) return false;
		ids.add(id);
		return true;
	});
}
