import { App } from '@capacitor/app';
import { Browser } from '@capacitor/browser';
import { Capacitor, CapacitorHttp } from '@capacitor/core';
import {
	apiAddress,
	readSecret,
	removeSecret,
	isHttpServer,
	serverAddress,
	verifyToken,
	saveSession,
	signOut,
	DnError,
	writeSecret,
	type Session
} from '../connection';
import { uiText } from '../i18n';

const CLIENT = 'otohari';
const CALLBACK = 'app.droppedneedle.mobile://connect';
const PENDING = 'dn.mobile.pending';
const DEVICE = 'dn.mobile.device';
type Attempt = {
	server: string;
	state: string;
	started: number;
};
type Pending = Attempt & ({ verifier: string; code?: string } | { token: string });

function base64url(bytes: ArrayBuffer) {
	return btoa(String.fromCharCode(...new Uint8Array(bytes)))
		.replaceAll('+', '-')
		.replaceAll('/', '_')
		.replace(/=+$/, '');
}

function randomValue() {
	return base64url(crypto.getRandomValues(new Uint8Array(32)).buffer);
}

function fresh(pending: Pending) {
	const age = Date.now() - pending.started;
	return age >= 0 && age <= 10 * 60_000;
}

// Serialize changes so a late browser reply cannot replace a newer sign-in.
let changes = Promise.resolve();
function change<T>(edit: () => Promise<T>): Promise<T> {
	const next = changes.then(edit);
	changes = next.then(
		() => {},
		() => {}
	);
	return next;
}

function revokeToken(server: string, token: string) {
	return signOut({ serverUrl: server, token, displayName: '' });
}

export async function cancelPairing() {
	const pending = await change(async () => {
		const current = await readSecret<Pending>(PENDING);
		await removeSecret(PENDING);
		return current;
	});
	if (pending && 'token' in pending) await revokeToken(pending.server, pending.token);
}

async function ifCurrent(state: string, edit: (pending: Pending) => Promise<void>) {
	return change(async () => {
		const current = await readSecret<Pending>(PENDING);
		if (current?.state !== state) return false;
		await edit(current);
		return true;
	});
}

export async function openSignIn(address: string) {
	const server = serverAddress(address);
	if (isHttpServer(server)) throw new Error('Browser sign-in requires HTTPS.');
	let device = await readSecret<string>(DEVICE);
	if (!device) {
		device = crypto.randomUUID().replaceAll('-', '').slice(0, 8).toUpperCase();
		await writeSecret(DEVICE, device);
	}
	const verifier = randomValue();
	const state = randomValue();
	const challenge = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
	const url = new URL(server + '/connect');
	url.search = new URLSearchParams({
		response_type: 'code',
		client_id: CLIENT,
		redirect_uri: CALLBACK,
		code_challenge: base64url(challenge),
		code_challenge_method: 'S256',
		state,
		name: (Capacitor.getPlatform() === 'ios' ? 'iPhone ' : 'Android ') + device
	}).toString();
	await change(() =>
		writeSecret(PENDING, { server, state, started: Date.now(), verifier } satisfies Pending)
	);
	try {
		await Browser.open({ url: url.href });
	} catch (error) {
		await ifCurrent(state, () => removeSecret(PENDING));
		throw error;
	}
}

function callback(address: string, state: string) {
	if (!address.startsWith(CALLBACK + '?') || address.includes('#')) return;
	const params = new URLSearchParams(address.slice(CALLBACK.length + 1));
	if (params.getAll('state').length !== 1 || params.get('state') !== state) return;
	const codes = params.getAll('code');
	const errors = params.getAll('error');
	if (errors.length === 1 && !codes.length) return { error: errors[0] };
	if (!errors.length && codes.length === 1 && /^[A-Za-z0-9_-]{43}$/.test(codes[0])) {
		return { code: codes[0] };
	}
}

class StartAgain extends Error {}

async function exchange(server: string, verifier: string, code: string) {
	if (isHttpServer(serverAddress(server))) throw new StartAgain('Browser sign-in requires HTTPS.');
	const result = await CapacitorHttp.request({
		method: 'POST',
		url: apiAddress(server, '/api/v3/auth/app-connect/token'),
		headers: { Accept: 'application/json', 'Content-Type': 'application/x-www-form-urlencoded' },
		data: new URLSearchParams({
			grant_type: 'authorization_code',
			client_id: CLIENT,
			redirect_uri: CALLBACK,
			code_verifier: verifier,
			code
		}).toString(),
		disableRedirects: true,
		responseType: 'json',
		connectTimeout: 10_000,
		readTimeout: 30_000
	});
	const contentType =
		Object.entries(result.headers).find(([key]) => key.toLowerCase() === 'content-type')?.[1] ?? '';
	if (result.status === 400 && contentType.includes('application/json'))
		throw new StartAgain(
			uiText('The sign-in code was refused or expired. Start browser sign-in again.')
		);
	if (result.status !== 200 || !contentType.includes('application/json'))
		throw new Error(
			uiText('Could not reach the DroppedNeedle token endpoint. Check the connection and retry.')
		);
	const data = result.data;
	if (
		data?.credential_kind !== 'device_session' ||
		data.token_type !== 'Bearer' ||
		typeof data.access_token !== 'string' ||
		!data.access_token ||
		/\s/.test(data.access_token)
	)
		throw new StartAgain(
			uiText('Set the OtoHari App Connect registration to Device session, then sign in again.')
		);
	return data.access_token as string;
}

export function watchSignIn(
	connected: (session: Session) => void,
	failed: (cause: unknown, retryable: boolean) => void,
	checking: (server: string) => void
) {
	let closed = false;
	let verifying: string | undefined;
	async function finish(url?: string) {
		const pending = await readSecret<Pending | (Attempt & { key: JsonWebKey })>(PENDING);
		if (closed || !pending || verifying === pending.state) return;
		if (!('verifier' in pending || 'token' in pending)) {
			// Updates can still have an unfinished, pre-App Connect handoff.
			await ifCurrent(pending.state, () => removeSecret(PENDING));
			return;
		}
		const reply = url ? callback(url, pending.state) : undefined;
		const savedCode = 'verifier' in pending ? pending.code : undefined;
		if (!fresh(pending)) {
			if (
				(await ifCurrent(pending.state, () => removeSecret(PENDING))) &&
				!closed &&
				(reply || savedCode || 'token' in pending)
			)
				failed(new StartAgain(uiText('This sign-in has expired. Start again.')), false);
			return;
		}
		if (!reply && !savedCode && !('token' in pending)) return;
		verifying = pending.state;
		try {
			if (reply && Capacitor.getPlatform() === 'ios') await Browser.close().catch(() => {});
			if (reply?.error !== undefined && !savedCode && !('token' in pending))
				throw new StartAgain(
					uiText(
						reply.error === 'access_denied'
							? 'Browser sign-in was cancelled.'
							: 'DroppedNeedle refused this sign-in. Start again.'
					)
				);
			let token: string;
			if ('token' in pending) {
				token = pending.token;
				checking(pending.server);
			} else {
				const code = savedCode || reply?.code;
				if (!code) return;
				if (
					!(await ifCurrent(pending.state, () => writeSecret(PENDING, { ...pending, code }))) ||
					closed
				)
					return;
				checking(pending.server);
				token = await exchange(pending.server, pending.verifier, code);
				// Codes are single-use. A profile retry (including after restart) uses the
				// issued token in secure storage, never a second trade of the same code.
				const approved: Pending = {
					server: pending.server,
					started: pending.started,
					state: pending.state,
					token
				};
				if (!(await ifCurrent(pending.state, () => writeSecret(PENDING, approved)))) {
					await revokeToken(pending.server, token);
					return;
				}
				if (closed) return;
			}
			const session = await verifyToken(pending.server, token);
			await ifCurrent(pending.state, async () => {
				if (closed) return;
				if (!fresh(pending)) throw new StartAgain(uiText('This sign-in has expired. Start again.'));
				await saveSession(session);
				await removeSecret(PENDING);
				if (!closed) connected(session);
			});
		} catch (error) {
			const terminal =
				error instanceof StartAgain ||
				(error instanceof DnError && error.status === 401 && error.code === 'UNAUTHORIZED');
			await ifCurrent(pending.state, async () => {
				if (terminal) await removeSecret(PENDING);
				if (!closed) failed(error, !terminal);
			});
		} finally {
			if (verifying === pending.state) verifying = undefined;
		}
	}
	async function retry(url?: string) {
		try {
			await finish(url);
		} catch (error) {
			if (!closed) failed(error, false);
		}
	}
	const listener = Capacitor.isNativePlatform()
		? App.addListener('appUrlOpen', ({ url }) => {
				void retry(url);
			})
		: null;
	if (listener) {
		void listener
			.then(async () => {
				const launch = await App.getLaunchUrl();
				await retry(launch?.url);
			})
			.catch((error) => {
				if (!closed) failed(error, false);
			});
	}
	return {
		retry: () => retry(),
		stop() {
			closed = true;
			void listener?.then((handle) => handle.remove()).catch(() => {});
		}
	};
}
