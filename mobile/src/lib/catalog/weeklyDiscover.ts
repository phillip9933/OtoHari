import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { getJson, mutateJson, postJson, type Session } from '../connection';
import { cover, path, type Album } from './catalog';
import type { DiscoverArtistRef } from './discovery';
import {
	type Answer,
	type Feedback,
	type Tuning,
	undoFeedback,
	undoTuning
} from './discoverFeedback';

export const weeklyDiscoverLabels = {
	'discover-weekly_set': 'This week',
	'discover-past_weeks': 'Past weeks',
	'discover-later': 'Later',
	'discover-taste': 'Your taste',
	'discover-told': 'What you told Discover'
} as const;
export function isWeeklyDiscover(id: string) {
	return Object.hasOwn(weeklyDiscoverLabels, id);
}

type AlbumRef = components['schemas']['AlbumRef'];
type PickState =
	| 'open'
	| 'asked'
	| 'awaiting_approval'
	| 'refused'
	| 'failed'
	| 'arrived'
	| 'later'
	| 'no'
	| 'known'
	| 'not_now'
	| 'not_artist';
type AlbumPick = { album: AlbumRef; reason: { line: string }; state?: PickState };
type Week = {
	week_start_at: number;
	picks: AlbumPick[];
	next_set_at: number;
	short_line?: string | null;
};
type WeekStatus = 'ready' | 'being_set_out' | 'reading_history' | 'kept_last_week' | 'nothing_yet';
type WeekResponse = { set?: Week | null; status: WeekStatus };
type Page<T> = { items: T[]; next_cursor: string | null };
type TasteGroup = {
	group_no: number;
	anchor_name: string;
	share: number;
	artists: { artist_mbid: string; name: string }[];
};
type StatedArtist = { artist_mbid: string; artist_name: string };
type ServerTuning = Tuning & { group_anchor_mbid?: string | null; group_label?: string | null };
type Origin = 'weekly_set' | 'dig_further' | 'later';
export type PickRow = {
	album: Album;
	artistId?: string | null;
	inLibrary: boolean;
	reason?: string;
	state?: PickState;
};
export type DiscoverRow =
	| { kind: 'album'; pick: PickRow }
	| { kind: 'artist'; artist: DiscoverArtistRef }
	| { kind: 'feedback'; entry: Feedback }
	| { kind: 'tuning'; entry: ServerTuning }
	| { kind: 'stated'; artist: StatedArtist };
export function discoverRowKey(row: DiscoverRow): string {
	switch (row.kind) {
		case 'album': {
			const album = row.pick.album;
			return (
				'album:' + (album.group || album.localId || JSON.stringify([album.artist, album.title]))
			);
		}
		case 'artist':
			return 'artist:' + row.artist.id;
		case 'stated':
			return 'stated:' + row.artist.artist_mbid;
		case 'feedback':
			return [row.kind, row.entry.target, row.entry.target_mbid].join(':');
		case 'tuning':
			return [
				row.kind,
				row.entry.kind,
				row.entry.group_anchor_mbid ? 'group' : 'target',
				row.entry.group_anchor_mbid || row.entry.target
			].join(':');
	}
}
export type DiscoverGroup = { title: string; rows: DiscoverRow[]; tasteNumber?: number };
export type WeeklyPage = {
	groups: DiscoverGroup[];
	note?: string;
	next?: string | null;
	shortLine?: string | null;
	updating?: boolean;
	offSources?: string[];
	sources?: ('listenbrainz' | 'lastfm')[];
	week?: { answered: number; total: number; nextSet: string };
};
export const answerLabels: Record<Answer, string> = {
	no: 'Pass on this album',
	know_it: 'Know it already',
	not_now: 'Not now',
	not_artist: 'Not this artist'
};
export const tuningLabels: Record<string, string> = {
	more_from_seed: 'More from this',
	less_from_seed: 'Less from this',
	phase: 'That was a phase',
	not_this_source: 'Not this source',
	less_of_kind: 'Less of this kind'
};
export const pickLabels: Record<PickState, string> = {
	open: '',
	asked: 'Requested',
	awaiting_approval: 'Awaiting approval',
	refused: 'Request declined',
	failed: 'Request failed',
	arrived: 'In your library',
	later: 'Saved for later',
	no: 'Passed',
	known: 'Already known',
	not_now: 'Not now',
	not_artist: 'Not this artist'
};
const weekNotes: Record<WeekStatus, string> = {
	ready: '',
	being_set_out: 'DroppedNeedle is preparing your weekly set.',
	reading_history: 'DroppedNeedle is reading your listening history.',
	kept_last_week: 'Showing your previous set while the new one is prepared.',
	nothing_yet: 'There are no weekly picks yet.'
};
const base = '/api/v3/discover/';
function albumRow(ref: AlbumRef, reason?: string, state?: PickState): DiscoverRow {
	return {
		kind: 'album',
		pick: {
			album: {
				title: ref.title,
				artist: ref.artist_name || '',
				year: ref.year,
				requested: ref.requested,
				group: ref.musicbrainz_id,
				localId: ref.local_id,
				art: cover(ref.musicbrainz_id, ref.local_id)
			},
			inLibrary: ref.in_library,
			artistId: ref.artist_id,
			reason,
			state
		}
	};
}
function pickRow(pick: AlbumPick) {
	return albumRow(pick.album, pick.reason.line, pick.state);
}
function pageUrl(path: string, limit: number, cursor?: string) {
	const query = new URLSearchParams({ limit: String(limit) });
	if (cursor) query.set('cursor', cursor);
	return base + path + '?' + query;
}
function date(milliseconds: number) {
	return new Date(milliseconds).toLocaleDateString(undefined, {
		year: 'numeric',
		month: 'short',
		day: 'numeric'
	});
}

export async function readWeeklyPage(
	session: Session,
	id: string,
	signal: AbortSignal,
	cursor?: string
): Promise<WeeklyPage> {
	switch (id) {
		case 'discover-weekly_set': {
			const { set, status } = await getJson<WeekResponse>(session, base + 'week', signal);
			const note = weekNotes[status];
			return {
				note,
				shortLine: set?.short_line,
				updating:
					status === 'being_set_out' || status === 'kept_last_week' || status === 'reading_history',
				groups: set ? [{ title: '', rows: set.picks.map(pickRow) }] : [],
				week: set
					? {
							answered: set.picks.filter((pick) => pick.state !== 'open').length,
							total: set.picks.length,
							nextSet: date(set.next_set_at)
						}
					: undefined
			};
		}
		case 'more': {
			const page = await getJson<Page<AlbumPick>>(
				session,
				pageUrl('week/more', 20, cursor),
				signal
			);
			return {
				groups: [{ title: 'Dig further', rows: page.items.map(pickRow) }],
				next: page.next_cursor
			};
		}
		case 'discover-past_weeks': {
			const page = await getJson<Page<Pick<Week, 'week_start_at' | 'picks'>>>(
				session,
				pageUrl('weeks', 8, cursor),
				signal
			);
			return {
				groups: page.items.map((week) => ({
					title: date(week.week_start_at),
					rows: week.picks.map(pickRow)
				})),
				next: page.next_cursor
			};
		}
		case 'discover-later': {
			const page = await getJson<Page<{ album: AlbumRef }>>(
				session,
				pageUrl('later', 40, cursor),
				signal
			);
			return {
				groups: [
					{ title: '', rows: page.items.map((row) => albumRow(row.album, undefined, 'later')) }
				],
				next: page.next_cursor
			};
		}
		case 'discover-taste': {
			const data = await getJson<{ groups: TasteGroup[]; updating: boolean }>(
				session,
				base + 'taste',
				signal
			);
			return {
				note: data.updating ? 'Your recommendations are updating.' : '',
				updating: data.updating,
				groups: data.groups.map((group) => ({
					title: group.anchor_name + ' · ' + Math.round(100 * group.share) + '%',
					tasteNumber: group.group_no,
					rows: group.artists.map((artist) => ({
						kind: 'artist',
						artist: { id: artist.artist_mbid, name: artist.name }
					}))
				}))
			};
		}
		case 'discover-told': {
			const [feedback, tunings, stated, prefs] = await Promise.all([
				getJson<{ items: Feedback[] }>(session, base + 'feedback', signal),
				getJson<{ items: ServerTuning[] }>(session, base + 'tunings', signal),
				getJson<{ items: StatedArtist[] }>(session, base + 'stated-artists', signal),
				getJson<{ primary_music_source?: string }>(session, '/api/v3/me/scrobble-preferences', signal).catch(() => undefined)
			]);
			const groups: DiscoverGroup[] = [];
			if (stated.items.length)
				groups.push({
					title: 'Artists you love',
					rows: stated.items.map((artist) => ({ kind: 'stated', artist }))
				});
			for (const [kind, title] of Object.entries(answerLabels)) {
				const rows = feedback.items.filter((row) => row.kind === kind);
				if (rows.length)
					groups.push({ title, rows: rows.map((entry) => ({ kind: 'feedback', entry })) });
			}
			for (const [kind, title] of Object.entries(tuningLabels)) {
				if (kind === 'not_this_source') continue;
				const seen = new Set<string>();
				const rows: DiscoverRow[] = [];
				for (const entry of tunings.items) {
					if (entry.kind !== kind) continue;
					if (entry.group_anchor_mbid) {
						if (seen.has(entry.group_anchor_mbid)) continue;
						seen.add(entry.group_anchor_mbid);
					}
					rows.push({ kind: 'tuning', entry });
				}
				if (rows.length) groups.push({ title, rows });
			}
			return {
				groups,
				sources: prefs?.primary_music_source ? ['lastfm', 'listenbrainz'] : ['listenbrainz'],
				offSources: tunings.items
					.filter((row) => row.kind === 'not_this_source')
					.map((row) => row.target)
			};
		}
		default:
			throw Error('Unknown Discover section.');
	}
}

export type PickAction = Answer | 'keep' | 'later' | 'remove';
export async function actOnPick(
	session: Session,
	pick: PickRow,
	action: PickAction,
	origin: Origin
): Promise<PickState> {
	const { group, title, artist } = pick.album;
	if (!group) throw Error('This album has no MusicBrainz release group.');
	const later = base + 'later/' + encodeURIComponent(group);
	if (action === 'remove') {
		await mutateJson(session, later, 'DELETE');
		return 'open';
	}
	if (action === 'later') {
		await mutateJson(session, later, 'PUT', {
			artist_mbid: pick.artistId,
			artist_name: artist,
			title
		});
		return 'later';
	}
	if (action === 'keep') {
		const result = await postJson<components['schemas']['IntakeResponse']>(
			session,
			'/api/v3/requests/albums',
			{
				musicbrainz_id: group,
				artist_mbid: pick.artistId,
				artist,
				album: title,
				made_from: origin
			}
		);
		if (!result.success)
			throw Error(result.message || 'DroppedNeedle could not accept the request.');
		return result.status === 'awaiting_approval' ? 'awaiting_approval' : 'asked';
	}
	await postJson(session, base + 'feedback', {
		kind: action,
		release_group_mbid: group,
		artist_mbid: pick.artistId,
		artist_name: artist,
		release_name: title,
		made_from: origin
	});
	return action === 'know_it' ? 'known' : action;
}
export function tuneTaste(
	session: Session,
	kind: 'more_from_seed' | 'less_from_seed' | 'phase',
	target: string | number
) {
	return postJson(session, base + 'tunings', {
		kind,
		...(typeof target === 'string' ? { target } : { group_no: target })
	});
}
export function stateArtist(session: Session, artist: DiscoverArtistRef) {
	return mutateJson(session, base + 'stated-artists/' + encodeURIComponent(artist.id), 'PUT', {
		artist_name: artist.name
	});
}
export function undoStatement(
	session: Session,
	row: Extract<DiscoverRow, { kind: 'tuning' | 'feedback' | 'stated' }>
) {
	if (row.kind === 'feedback') return undoFeedback(session, row.entry, false);
	if (row.kind === 'tuning') {
		const { kind, target, group_anchor_mbid } = row.entry;
		if (group_anchor_mbid) {
			return mutateJson(
				session,
				base +
					'tunings/' +
					encodeURIComponent(kind) +
					'/' +
					encodeURIComponent(target) +
					'?group=true',
				'DELETE'
			);
		}
		return undoTuning(session, row.entry);
	}
	return mutateJson(
		session,
		base + 'stated-artists/' + encodeURIComponent(row.artist.artist_mbid),
		'DELETE'
	);
}

export function setDiscoverSource(
	session: Session,
	source: 'lastfm' | 'listenbrainz',
	enabled: boolean
) {
	return enabled
		? undoTuning(session, { kind: 'not_this_source', target: source, name: source })
		: postJson(session, base + 'tunings', { kind: 'not_this_source', target: source });
}
export async function findStatedArtist(
	session: Session,
	query: string,
	signal: AbortSignal
): Promise<DiscoverArtistRef[]> {
	const reply = await getJson<components['schemas']['SuggestResponse']>(
		session,
		path('/api/v3/search/suggest', {}, { q: query, limit: 10 }),
		signal
	);
	return reply.results.flatMap((row) =>
		row.kind === 'artist' && row.musicbrainz_id ? [{ id: row.musicbrainz_id, name: row.title }] : []
	);
}
