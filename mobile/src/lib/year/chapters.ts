import type { RecapInsights, YearReview } from './review';

export type Chapter =
	'minutes' | 'streak' | 'plays' | 'songs' | 'artists' | 'genres' | 'album' | 'months' | 'encore';

export function yearChapters(review: YearReview, insights: RecapInsights): Chapter[] {
	const chapters: Chapter[] = [];
	if (review.listened_ms > 0) chapters.push('minutes');
	if (review.longest_streak?.days) chapters.push('streak');
	chapters.push('plays');
	if (review.top_songs.length) chapters.push('songs');
	if (review.top_artists.length) chapters.push('artists');
	if (insights.genres.length) chapters.push('genres');
	if (review.top_albums.length) chapters.push('album');
	if (review.months.filter((plays) => plays > 0).length > 1) chapters.push('months');
	return [...chapters, 'encore'];
}

export const chapterTitles: Record<Chapter, string> = {
	minutes: 'Minutes of music',
	streak: 'Longest listening streak',
	plays: 'Song plays',
	songs: 'Your top songs',
	artists: 'Your top artists',
	genres: 'Genres in your top songs',
	album: 'Your top album',
	months: 'Monthly listening',
	encore: 'Keep the music'
};

export function chapterTitle(chapter: Chapter, review: YearReview) {
	return chapter === 'genres' && review.top_genres !== undefined ? 'Your top genres' : chapterTitles[chapter];
}
