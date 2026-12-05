import { getJson, type Session } from '../connection';
import { path } from './catalog';
import type { components } from '../../../../frontend/src/lib/api/v3/openapi';

export function safePreview(value: unknown): value is string {
	if (typeof value !== 'string') return false;
	try {
		const url = new URL(value);
		return url.protocol === 'https:' && !url.username && !url.password;
	} catch {
		return false;
	}
}
export async function albumSamples(
	session: Session,
	album: { artist: string; title: string },
	signal: AbortSignal,
	count?: number
) {
	const result = await getJson<components['schemas']['AlbumPreviewResponse']>(
		session,
		path('/api/v3/discover/album-preview', {}, { artist: album.artist, album: album.title, count }),
		signal
	);
	return (result.tracks ?? []).filter((track) => safePreview(track.preview_url));
}
