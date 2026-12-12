import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { DnError, getJson, type Session } from '../connection';
import { cover, path, playerTrack } from '../catalog/catalog';
import { addLocalTracks, createPlaylist, playlists, renamePlaylist } from '../catalog/playlists';
import { validLocalFileId } from '../offline/tracks';
import { uiText } from '../i18n';
import { accountId } from '../boards/layout';
import type { PlayerTrack } from '../player';

import { validYear, validSummary, reviewPath, type YearSummary } from './yearIndex';
export { listReviewYears, type YearSummary } from './yearIndex';

interface Ranked {
	name: string;
	plays: number;
}
interface CoverRef {
	release_group_mbid: string | null;
	cover_available: boolean;
	art_missing: boolean;
}
export interface YearReviewSong extends Ranked, CoverRef {
	id: string | null;
	artist_name: string;
	album_name: string | null;
	album_id: string | null;
}
export interface YearReviewArtist extends Ranked {
	listened_ms?: number;
	id: string | null;
	mbid: string | null;
	art_missing: boolean;
}
export interface YearReviewAlbum extends Ranked, CoverRef {
	id: string;
	artist_name: string;
}
export interface YearReview extends YearSummary {
	songs?: number;
	top_genres?: Ranked[];
	month_artists?: (YearReviewArtist | null)[];
	zone: string;
	first_day: string;
	last_day: string;
	artists: number;
	days_played: number;
	listened_ms: number;
	plays_without_length: number;
	top_songs: YearReviewSong[];
	top_artists: YearReviewArtist[];
	top_albums: YearReviewAlbum[];
	months: number[];
	busiest_month: { month: number; plays: number; album: YearReviewAlbum | null } | null;
	first_play: { played_at_ms: number; song: string; artist: string } | null;
	busiest_day: { date: string; plays: number } | null;
	longest_streak: { days: number; first_day: string; last_day: string } | null;
	new_artists: {
		count: number;
		artists: YearReviewArtist[];
		first: { artist: YearReviewArtist; date: string } | null;
	} | null;
}

const rankedLimit = 10;
const count = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

const recapCacheSize = 8;
const label = (value: unknown) => typeof value === 'string' ? value.slice(0, 512) : '';
const date = (value: unknown) =>
	typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : '';
const localId = (value: unknown) =>
	typeof value === 'string' && value.length <= 256 && validLocalFileId(value) ? value : null;

function ranked<T extends Ranked, U>(rows: T[], project: (row: T) => U, limit = rankedLimit) {
	return Array.isArray(rows)
		? rows.slice(0, limit)
			.filter((item) => item && typeof item.name === 'string' && count(item.plays))
			.map(project)
		: [];
}

function rank(row: Ranked): Ranked {
	return { name: label(row.name), plays: row.plays };
}

function artwork(row: CoverRef): CoverRef {
	return {
		release_group_mbid: localId(row.release_group_mbid),
		cover_available: row.cover_available === true,
		art_missing: row.art_missing === true
	};
}

function artist(row: YearReviewArtist): YearReviewArtist {
	return {
		...rank(row), id: localId(row.id), mbid: localId(row.mbid),
		listened_ms: count(row.listened_ms) ? row.listened_ms : undefined,
		art_missing: row.art_missing === true
	};
}

function album(row: YearReviewAlbum | null): YearReviewAlbum | null {
	const id = localId(row?.id);
	return row && id && typeof row.name === 'string' && count(row.plays)
		? { ...rank(row), ...artwork(row), id, artist_name: label(row.artist_name) }
		: null;
}

export async function getYearReview(
	session: Session,
	year: number,
	signal?: AbortSignal
): Promise<YearReview> {
	if (!validYear(year)) throw Error(uiText('Choose a valid recap year.'));
	const review = await getJson<YearReview>(session, reviewPath(year), signal);
	if (
		!validSummary(review) ||
		review.year !== year ||
		![review.listened_ms, review.plays_without_length, review.artists, review.days_played].every(
			count
		)
	) {
		throw Error(uiText('DN returned an incomplete recap.'));
	}
	const { busiest_month: month, first_play: first, busiest_day: day, longest_streak: streak, new_artists: newArtists } = review;
	return {
		year: review.year,
		plays: review.plays,
		state: review.state,
		zone: label(review.zone),
		first_day: date(review.first_day),
		last_day: date(review.last_day),
		artists: review.artists,
		days_played: review.days_played,
		listened_ms: review.listened_ms,
		plays_without_length: review.plays_without_length,
		songs: count(review.songs) ? review.songs : undefined,
		top_genres: Array.isArray(review.top_genres) ? ranked(review.top_genres, rank, 5) : undefined,
		month_artists: Array.isArray(review.month_artists) && review.month_artists.length === 12
			? review.month_artists.map(row => row && typeof row.name === 'string' && count(row.plays) ? artist(row) : null)
			: undefined,
		top_songs: ranked(review.top_songs, row => ({
			...rank(row), ...artwork(row),
			id: localId(row.id), album_id: localId(row.album_id),
			artist_name: label(row.artist_name), album_name: label(row.album_name) || null
		})),
		top_artists: ranked(review.top_artists, artist),
		top_albums: ranked(review.top_albums, album).filter(row => row !== null),
		months: Array.isArray(review.months) && review.months.length === 12 && review.months.every(count)
			? review.months : [],
		busiest_month: month && count(month.month) && month.month >= 1 && month.month <= 12 && count(month.plays)
			? { month: month.month, plays: month.plays, album: album(month.album) }
			: null,
		first_play: first && count(first.played_at_ms)
			? { played_at_ms: first.played_at_ms, song: label(first.song), artist: label(first.artist) }
			: null,
		busiest_day: day && count(day.plays) ? { date: date(day.date), plays: day.plays } : null,
		longest_streak: streak && count(streak.days)
			? { days: streak.days, first_day: date(streak.first_day), last_day: date(streak.last_day) }
			: null,
		new_artists: newArtists && count(newArtists.count)
			? {
				count: newArtists.count,
				artists: ranked(newArtists.artists, artist, 8),
				first: newArtists.first?.artist && typeof newArtists.first.artist.name === 'string' && count(newArtists.first.artist.plays)
					? { artist: artist(newArtists.first.artist), date: date(newArtists.first.date) }
					: null
			}
			: null
	};
}

/** A single visit to Your Year shares results across its story, archive and comparison. */
export function yearReviewReader(session: Session) {
	const saved = new Map<number, YearReview>();
	return async (year: number, signal: AbortSignal) => {
		signal.throwIfAborted();
		const cached = saved.get(year);
		if (cached) {
			saved.delete(year);
			saved.set(year, cached);
			return cached;
		}
		const result = await getYearReview(session, year, signal);
		signal.throwIfAborted();
		if (saved.size >= recapCacheSize && !saved.has(year)) {
			const oldest = saved.keys().next().value;
			if (oldest !== undefined) saved.delete(oldest);
		}
		saved.set(year, result);
		return result;
	};
}

export function reviewCover(row: YearReviewSong | YearReviewAlbum): string | undefined {
	const album = 'album_id' in row ? row.album_id : row.id;
	return cover(
		validLocalFileId(row.release_group_mbid) ? row.release_group_mbid : undefined,
		validLocalFileId(album) ? album : undefined,
		row.art_missing,
		row.cover_available === true
	);
}

export function recapTracks(review: YearReview): PlayerTrack[] {
	const seen = new Set<string>();
	return review.top_songs.slice(0, rankedLimit).flatMap((s) => {
		if (!validLocalFileId(s.id) || seen.has(s.id)) return [];
		seen.add(s.id);
		return [
			{
				...playerTrack(s.id, s.name, s.artist_name, s.album_name || '', reviewCover(s)),
				albumId: validLocalFileId(s.album_id) ? s.album_id : undefined,
				releaseGroupMbid: validLocalFileId(s.release_group_mbid) ? s.release_group_mbid : undefined
			}
		];
	});
}

export interface RecapInsights {
	genres: Ranked[];
	artistMinutes: { name: string; minutes: number }[];
}
type TrackView = components['schemas']['TrackView'];
function cleanTag(name: string) {
	return name.normalize('NFC').trim().replace(/\s+/gu, ' ');
}

/** Only attributes plays from the ranked songs, using their exact local library copies. */
export async function getRecapInsights(
	session: Session,
	review: YearReview,
	signal?: AbortSignal
): Promise<RecapInsights> {
	// DN 3.4 ranks the full year's genres and supplies milliseconds on each artist row.
	// An empty genre list is a result and must not trigger the older top-song estimate.
	if (review.top_genres !== undefined) return { genres: review.top_genres, artistMinutes: [] };
	const albums = new Map<string, YearReviewSong[]>();
	for (const song of review.top_songs.slice(0, rankedLimit)) {
		const id = song.album_id;
		if (!validLocalFileId(song.id) || !validLocalFileId(id)) continue;
		const group = albums.get(id);
		if (group) group.push(song);
		else albums.set(id, [song]);
	}
	// The bulk resolver takes disc/track positions only. DN can filter the track list by album
	// and title. Read one bounded page per distinct album, then trust only exact track IDs.
	const groups = [...albums];
	const matches = new Map<string, TrackView>();
	for (let i = 0; i < groups.length; i += 3) {
		signal?.throwIfAborted();
		await Promise.all(
			groups.slice(i, i + 3).map(async ([id, picks]) => {
				try {
					const limit = picks.length === 1 ? 24 : 100;
					const page = await getJson<{ items: TrackView[] }>(
						session,
						path(
							'/api/v3/library/tracks',
							{},
							{
								album_id: id,
								q: picks.length === 1 ? picks[0].name : undefined,
								limit
							}
						),
						signal
					);
					const rows = Array.isArray(page?.items) ? page.items.slice(0, limit) : [];
					for (const song of picks) {
						const row = rows.find((t) => t?.id === song.id && t.album_id === id);
						if (row) matches.set(row.id, row);
					}
				} catch (cause) {
					signal?.throwIfAborted();
					if (cause instanceof DnError && [401, 403].includes(cause.status)) throw cause;
				}
			})
		);
	}
	const genres = new Map<string, Ranked>();
	const artistSeconds = new Map<string, number>();
	for (const song of review.top_songs.slice(0, rankedLimit)) {
		const track = song.id ? matches.get(song.id) : undefined;
		if (!track) continue;
		// TrackView exposes one genre tag. Punctuation can be part of its actual name.
		const name = typeof track.genre === 'string' ? cleanTag(track.genre) : '';
		if (name) {
			const key = name.toLowerCase();
			const total = genres.get(key);
			if (total) total.plays += song.plays;
			else genres.set(key, { name, plays: song.plays });
		}
		const seconds =
			typeof track.duration_seconds === 'number' ? track.duration_seconds * song.plays : 0;
		if (!Number.isFinite(seconds) || seconds <= 0) continue;
		const credit = cleanTag(song.artist_name).toLowerCase();
		const names = review.top_artists.filter((a) => cleanTag(a.name).toLowerCase() === credit);
		const artist =
			review.top_artists.find((a) => a.id && a.id === track.artist_id) ??
			(names.length === 1 && (!names[0].id || !track.artist_id) ? names[0] : undefined);
		// The display groups by name. Don't ascribe one person's minutes to a namesake.
		if (artist && !review.top_artists.some((a) => a !== artist && a.name === artist.name)) {
			artistSeconds.set(artist.name, (artistSeconds.get(artist.name) ?? 0) + seconds);
		}
	}
	return {
		genres: [...genres.values()].sort((a, b) => b.plays - a.plays || a.name.localeCompare(b.name)),
		artistMinutes: review.top_artists.flatMap(({ name }) => {
			const seconds = artistSeconds.get(name);
			return seconds === undefined ? [] : [{ name, minutes: Math.round(seconds / 60) }];
		})
	};
}

type SavedPlaylist = { id: string; name: string };
const saving = new Map<string, Promise<SavedPlaylist>>();

/** A private DN playlist snapshot. The server enforces unique source_ref per owner. */
export async function saveRecapPlaylist(
	session: Session,
	review: YearReview
): Promise<SavedPlaylist> {
	const key = JSON.stringify([session.serverUrl, await accountId(session), review.year]);
	const active = saving.get(key);
	if (active) return active;
	const operation = save().finally(() => saving.delete(key));
	saving.set(key, operation);
	return operation;

	async function save() {
		const tracks = recapTracks(review);
		if (!tracks.length || !validYear(review.year))
			throw Error(uiText('No recap songs are available in your library.'));
		const source = 'otohari-year:' + review.year;
		const name = uiText('Your Year') + ' ' + review.year;
		const storageKey = 'otohari.year-playlist-draft.' + key;
		const oldDraft = localStorage.getItem(storageKey);
		// Persist the temporary name before the create request. Only its originating
		// device can resume an empty draft after a lost response or app restart.
		const draft = oldDraft || name + ' [OH-' + crypto.randomUUID().slice(0, 13) + ']';
		const find = async () =>
			(await playlists(session)).find((p) => p.is_owner && p.source_ref === source);
		let target = await find();
		if (!target) {
			localStorage.setItem(storageKey, draft);
			try {
				target = await createPlaylist(session, draft, source);
			} catch (cause) {
				if (!(cause instanceof DnError && cause.status === 409)) throw cause;
				target = await find();
				if (!target) throw cause;
			}
		}
		if (
			!validLocalFileId(target.id) ||
			!target.is_owner ||
			target.source_ref !== source ||
			!count(target.track_count) ||
			typeof target.name !== 'string'
		)
			throw Error(uiText('DN returned an incomplete playlist.'));
		const unfinished = / \[OH-[a-f\d]{8}-[a-f\d]{4}\]$/.test(target.name);
		if (unfinished) {
			if (target.is_public !== false || target.is_shared !== false)
				throw Error(uiText('Make the recap draft private before saving it.'));
			// DN adds this batch in one transaction. On retry a nonempty draft has
			// already received it, including when its original response was lost.
			if (target.track_count === 0) {
				if (target.name !== draft)
					throw Error(uiText('Finish saving this recap on the device that started it.'));
				const added = await addLocalTracks(session, target.id, tracks);
				if (!Array.isArray(added?.tracks) || added.tracks.length !== tracks.length)
					throw Error(uiText('DN returned an incomplete playlist.'));
			}
			const renamed = await renamePlaylist(session, target.id, name);
			if (
				renamed?.id !== target.id ||
				renamed.name !== name ||
				renamed.source_ref !== source ||
				renamed.is_owner !== true
			)
				throw Error(uiText('DN returned an incomplete playlist.'));
			target = renamed;
		}
		localStorage.removeItem(storageKey);
		return { id: target.id, name: target.name };
	}
}
