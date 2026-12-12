import { Capacitor } from '@capacitor/core';
import { readSmallResponse } from '../readSmallResponse';
import { combineSignals } from '../abortSignals';
import { limitedBlob } from '../limitedBlob';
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
export async function readProviderSample(url: string, signal: AbortSignal) {
	if (!safePreview(url)) throw Error('This sample address is unavailable.');
	const origin = new URL(url);
	const host = origin.hostname;
	const knownProvider = !origin.port && (
		host.endsWith('.dzcdn.net') || host.endsWith('.mzstatic.com') || host === 'audio-ssl.itunes.apple.com'
	);
	// Native media providers do not always send CORS headers. The bridge independently
	// permits these delivery hosts and never attaches DroppedNeedle credentials.
	if (Capacitor.isNativePlatform() && knownProvider) {
		const result = await readSmallResponse(origin.origin, url, '', 'provider-preview', signal);
		if (![200, 206].includes(result.status) || !result.data)
			throw Error('The provider did not return an audio sample.');
		return new Blob([Uint8Array.from(atob(result.data), (char) => char.charCodeAt(0))], { type: result.type });
	}
	const response = await fetch(url, {
		signal: combineSignals(signal, AbortSignal.timeout(30_000)),
		headers: { Accept: 'audio/*, application/octet-stream' },
		credentials: 'omit',
		redirect: 'error',
		cache: 'no-store',
		referrerPolicy: 'no-referrer'
	});
	const type = (response.headers.get('content-type') ?? '').split(';')[0].trim().toLowerCase();
	if (!response.ok || !/^(audio\/[^;]+|application\/(octet-stream|flac|ogg))$/.test(type)) {
		await response.body?.cancel();
		throw Error('The provider did not return an audio sample.');
	}
	return limitedBlob(response, 2 * 1024 * 1024);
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
