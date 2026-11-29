import { DnError, getJson, type Session } from '../connection';

type Registry = { pages?: { discover?: { key: string }[] } };
const cacheKey = (server: string) => 'otohari.discover.registry.' + server;
const byServer = new Map<string, boolean>();
const observations = new WeakMap<Session, boolean>();

// Read the server's section registry, including hidden sections. An empty weekly set
// or an unfinished sound scan says nothing about which API the server supports.
export function rememberDiscoverVersion(session: Session, prefs: Registry) {
	const rows = prefs.pages?.discover;
	if (!rows?.length) return;
	const modern = rows.some((row) => row.key === 'weekly_set');
	if (!modern && !rows.some((row) => row.key === 'top_picks' || row.key === 'discover_queue'))
		return;
	observations.set(session, modern);
	byServer.set(session.serverUrl, modern);
	try {
		const key = cacheKey(session.serverUrl);
		const value = modern ? '3.2' : '3.1';
		if (localStorage.getItem(key) !== value) localStorage.setItem(key, value);
	} catch {
		// The signed-in session still works when device storage is full.
	}
}

export function knownStockDiscover(server: string) {
	try {
		return byServer.get(server) ?? localStorage.getItem(cacheKey(server)) === '3.2';
	} catch {
		return byServer.get(server) ?? false;
	}
}

export async function stockDiscover(session: Session) {
	if (!observations.has(session)) {
		try {
			rememberDiscoverVersion(
				session,
				await getJson<Registry>(session, '/api/v3/me/section-prefs')
			);
		} catch (error) {
			if (!(error instanceof DnError && error.status === 404)) throw error;
			observations.set(session, false);
		}
	}
	return observations.get(session) ?? knownStockDiscover(session.serverUrl);
}
