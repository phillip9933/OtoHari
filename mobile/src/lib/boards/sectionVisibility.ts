import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { getJson, type Session } from '../connection';
import { available, hasDeviceVisibility, inheritVisibility, yearReviewWidget } from './layout';
import {
	knownStockDiscover,
	rememberDiscoverVersion,
	stockDiscover
} from '../catalog/discoverVersion';

type Schema = components['schemas'];
export type SectionPrefs = Schema['SectionPrefsResponse'];
const endpoint = '/api/v3/me/section-prefs';

// Only map the same section on the same page. A Discover shelf pinned to Home
// must never toggle the web Discover page as a side effect of editing Home.
const homeLibrary: Record<string, string> = {
	'library-recently-added': 'recently_added',
	'library-recently-played': 'recently_played',
	'library-albums': 'library_albums',
	'library-artists': 'library_artists'
};
function sharedSection(rows: Schema['SectionPrefItem'][] | undefined, id: string) {
	if (id === yearReviewWidget.id) return undefined;
	const key = id.startsWith('discover-') ? id.slice('discover-'.length) : homeLibrary[id];
	return key ? rows?.find((row) => row.key === key) : undefined;
}
export async function getVisibility(session: Session, signal?: AbortSignal) {
	const prefs = await getJson<SectionPrefs>(session, endpoint, signal);
	rememberDiscoverVersion(session, prefs);
	return prefs;
}
// Import the previously visible layout once per listener and board. Future DN
// preference changes only govern which content the server makes available.
export async function prepareBoardLayout(
	session: Session,
	user: string,
	board: 'home' | 'discover',
	signal?: AbortSignal
) {
	if (hasDeviceVisibility(session.serverUrl, user, board)) return stockDiscover(session);
	const prefs = await getVisibility(session, signal);
	const stock = knownStockDiscover(session.serverUrl);
	for (const page of ['home', 'discover'] as const) {
		const rows = prefs.pages?.[page];
		if (!Array.isArray(rows)) continue;
		const hidden = available(page, stock)
			.filter((item) => sharedSection(rows, item.id)?.enabled === false)
			.map((item) => item.id);
		inheritVisibility(session.serverUrl, user, page, hidden);
	}
	return stock;
}
