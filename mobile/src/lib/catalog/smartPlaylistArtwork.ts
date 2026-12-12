import { readable } from 'svelte/store';
import type { Session } from '../connection';
import type { PlayerTrack } from '../player';

const changes = new EventTarget();
const maxCovers = 4;

function artworkKey(session: Session, id: string) {
	return 'dn.mobile.smart-artwork.v1.' + JSON.stringify([session.serverUrl, session.userId, id]);
}

export function smartArtworkId(id: string) {
	return id.startsWith('smart:') || id.startsWith('dn-smart:');
}

export function trackArtwork(tracks: readonly PlayerTrack[]) {
	const covers = new Set<string>();
	for (const { artworkUrl } of tracks) {
		if (artworkUrl?.startsWith('/api/v3/')) covers.add(artworkUrl);
		if (covers.size === maxCovers) break;
	}
	return [...covers];
}

export function smartArtwork(session: Session, id: string) {
	return readable<string[]>([], (set) => {
		if (!session.userId || !smartArtworkId(id)) return;
		const key = artworkKey(session, id);
		try {
			const saved: unknown = JSON.parse(localStorage.getItem(key) ?? 'null');
			if (Array.isArray(saved))
				set(saved.filter((url) => typeof url === 'string' && url.startsWith('/api/v3/')).slice(0, maxCovers));
		} catch {
			/* The current playlist can still derive artwork from its tracks. */
		}
		const replace = (event: Event) => set((event as CustomEvent<string[]>).detail);
		changes.addEventListener(key, replace);
		return () => changes.removeEventListener(key, replace);
	});
}

export function rememberSmartArtwork(session: Session, id: string, covers: string[]) {
	if (!session.userId) return;
	const key = artworkKey(session, id);
	try {
		if (covers.length) {
			const value = JSON.stringify(covers);
			if (localStorage.getItem(key) === value) return;
			localStorage.setItem(key, value);
		} else localStorage.removeItem(key);
	} catch {
		/* Artwork is still available during this session. */
	}
	changes.dispatchEvent(new CustomEvent(key, { detail: covers }));
}
