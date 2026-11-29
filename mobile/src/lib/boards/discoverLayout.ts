// Keep the first placement when two saved shelves become the same section in 3.2.
const replacements: Record<string, string> = {
	discover_queue: 'weekly_set',
	top_picks: 'weekly_set',
	listeners_like_you: 'weekly_set',
	because_you_listen_to: 'taste',
	artists_you_might_like: 'weekly_set',
	popular_in_your_genres: 'popular_albums',
	fresh_releases: 'new_from_your_artists',
	new_from_followed: 'new_from_your_artists',
	missing_essentials: 'gaps_in_your_artists',
	rediscover: 'from_your_shelves',
	unexplored_genres: 'genre_list',
	globally_trending: 'trending_artists'
};
const retired = new Set([
	'lastfm_recent_scrobbles',
	'lastfm_weekly_artist_chart',
	'lastfm_weekly_album_chart'
]);
const modern = new Set([
	'weekly_set',
	'past_weeks',
	'later',
	'taste',
	'told',
	'new_from_your_artists',
	'gaps_in_your_artists',
	'from_your_shelves',
	'sound_bench'
]);

export const stockDefaults = [
	'weekly_set',
	'new_from_your_artists',
	'gaps_in_your_artists',
	'from_your_shelves',
	'sound_bench',
	'daily_mixes',
	'radio_sections',
	'genre_list'
].map((key) => 'discover-' + key);

export function migratedDiscoverId(id: string): string | undefined {
	if (!id.startsWith('discover-')) return id;
	const key = id.slice(9);
	if (retired.has(key)) return undefined;
	return 'discover-' + (replacements[key] ?? key);
}

export function supportedDiscoverId(id: string, stock: boolean) {
	if (!id.startsWith('discover-')) return true;
	return stock ? migratedDiscoverId(id) === id : !modern.has(id.slice(9));
}
