import { inspectCover } from './catalog/playlistCoverImage';
import { limitedBlob } from './limitedBlob';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { combineSignals } from './abortSignals';
import { secureRandomId } from './olderWebView';

type Kind = 'search' | 'json' | 'auth' | 'artwork' | 'preview' | 'provider-preview';
type JsonRequest = { method: string; body?: string; contentType?: string };
export const isJsonType = (type: string) => /^application\/(?:json|[\w.+-]+\+json)$/.test(type);
const isJson = (kind: Kind) => kind === 'search' || kind === 'json' || kind === 'auth';
type ReadResult = { status: number; type: string; data?: string };
const native = registerPlugin<{
	read(args: {
		id: string;
		url: string;
		server: string;
		token: string;
		kind: Kind;
		method: string;
		body?: string;
		contentType?: string;
	}): Promise<ReadResult>;
	cancel(args: { id: string }): Promise<void>;
}>('DNRead');

const previewBytes = 2 * 1024 * 1024;
const artworkBytes = 8 * 1024 * 1024;

function checkArtwork(bytes: Uint8Array, type: string) {
	try {
		inspectCover(bytes, type, 16_000_000);
	} catch {
		throw Error('The server returned unsupported or oversized artwork.');
	}
}

export function validCachedArtwork(source: string): boolean {
	const header = /^data:(image\/(?:jpeg|png|webp|avif|gif));base64,/.exec(source);
	if (!header || source.length - header[0].length > Math.ceil(artworkBytes / 3) * 4) return false;
	try {
		checkArtwork(
			Uint8Array.from(atob(source.slice(header[0].length)), (char) => char.charCodeAt(0)),
			header[1]
		);
		return true;
	} catch {
		return false;
	}
}

function base64(blob: Blob) {
	return new Promise<string>((resolve, reject) => {
		const reader = new FileReader();
		reader.onload = () => resolve(String(reader.result).split(',')[1] ?? '');
		reader.onerror = () => reject(new Error('Could not read the response.'));
		reader.readAsDataURL(blob);
	});
}

export async function readSmallResponse(
	server: string,
	url: string,
	token: string,
	kind: Kind,
	signal?: AbortSignal,
	request: JsonRequest = { method: 'GET' }
): Promise<ReadResult> {
	signal?.throwIfAborted();
	if (Capacitor.isNativePlatform()) {
		const id = secureRandomId();
		const pending = native.read({ id, server, url, token, kind, ...request });
		const cancel = () => {
			void native.cancel({ id }).catch(() => {});
		};
		signal?.addEventListener('abort', cancel, { once: true });
		try {
			const result = await pending;
			if (kind === 'artwork' && result.status === 200 && result.data) {
				const bytes = Uint8Array.from(atob(result.data), (char) => char.charCodeAt(0));
				checkArtwork(bytes, result.type);
			}
			return result;
		} finally {
			signal?.removeEventListener('abort', cancel);
			signal?.throwIfAborted();
		}
	}
	const headers: Record<string, string> = {
		Accept:
			kind === 'preview'
				? 'audio/*, application/octet-stream'
				: kind === 'artwork'
					? 'image/*'
					: 'application/json'
	};
	if (token) headers.Authorization = 'Bearer ' + token;
	if (request.contentType) headers['Content-Type'] = request.contentType;
	if (kind === 'preview') headers.Range = 'bytes=0-' + (previewBytes - 1);
	const timeout = AbortSignal.timeout(30_000);
	const response = await fetch(url, {
		headers,
		method: request.method,
		body: request.body,
		signal: signal ? combineSignals(signal, timeout) : timeout,
		credentials: 'omit',
		redirect: 'error',
		cache: 'no-store',
		referrerPolicy: 'no-referrer'
	});
	const status = response.status;
	const type = (response.headers.get('content-type') ?? '').split(';')[0].trim().toLowerCase();
	if ((kind === 'artwork' && status === 202) || (isJson(kind) && status === 204)) {
		await response.body?.cancel();
		return { status, type };
	}
	if (!response.ok) {
		if (isJsonType(type))
			return { status, type, data: await (await limitedBlob(response, 32768)).text() };
		await response.body?.cancel();
		return { status, type };
	}
	const valid =
		kind === 'preview'
			? status === 206 && /^(audio\/[^;]+|application\/(octet-stream|flac|ogg))$/.test(type)
			: kind === 'artwork'
				? status === 200 && /^image\/(jpeg|png|webp|avif|gif)$/.test(type)
				: isJsonType(type);
	if (!valid) {
		await response.body?.cancel();
		if (isJson(kind)) return { status, type };
		throw Error('The server returned an unsupported response.');
	}
	const limit = kind === 'preview' ? previewBytes : kind === 'auth' ? 256 * 1024 : artworkBytes;
	const blob = await limitedBlob(response, limit);
	if (kind === 'artwork') checkArtwork(new Uint8Array(await blob.arrayBuffer()), type);
	return { status, type, data: isJson(kind) ? await blob.text() : await base64(blob) };
}
