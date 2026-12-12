import { App } from '@capacitor/app';
import { Browser } from '@capacitor/browser';
import { Capacitor } from '@capacitor/core';
import {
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
import { isJsonType } from '../readSmallResponse';
import {
	appConnectClient,
	appConnectRequest,
	appConnectToken,
	expiredSignIn,
	parseAppConnectResponse,
	pollDeviceGrant,
	requestDeviceGrant,
	StartAgain,
	type DeviceChallenge,
	type DeviceGrant
} from './deviceAuthorization';

const CALLBACK = 'app.droppedneedle.mobile://connect';
const PENDING = 'dn.mobile.pending';
const DEVICE = 'dn.mobile.device';
type Attempt = {
	server: string;
	state: string;
	started: number;
};
type DeviceAttempt = Attempt & DeviceGrant;
type Pending = Attempt & ({ verifier: string; code?: string } | { token: string } | DeviceGrant);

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
	if ('deviceCode' in pending) return Date.now() < pending.expiresAt;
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

// Only abandon an unfinished attempt. Successful handoff removes PENDING
// inside ifCurrent and transfers ownership of the token to the saved session.
async function replaceAttempt(next?: Pending, expectedState?: string) {
	const result = await change(async () => {
		const current = await readSecret<Pending>(PENDING);
		if (expectedState !== undefined && current?.state !== expectedState) return;
		if (next) await writeSecret(PENDING, next);
		else await removeSecret(PENDING);
		return { current };
	});
	const previous = result?.current;
	if (previous && 'token' in previous) await revokeToken(previous.server, previous.token);
	return !!result;
}

export async function cancelPairing() {
	await replaceAttempt();
}

async function ifCurrent(state: string, edit: (pending: Pending) => Promise<void>) {
	return change(async () => {
		const current = await readSecret<Pending>(PENDING);
		if (current?.state !== state) return false;
		await edit(current);
		return true;
	});
}

async function deviceName() {
	let device = await readSecret<string>(DEVICE);
	if (!device) {
		device = Array.from(crypto.getRandomValues(new Uint8Array(4)), (byte) =>
			byte.toString(16).padStart(2, '0')
		)
			.join('')
			.toUpperCase();
		await writeSecret(DEVICE, device);
	}
	return (Capacitor.getPlatform() === 'ios' ? 'iPhone ' : 'Android ') + device;
}

export async function startDeviceSignIn(address: string) {
	const server = serverAddress(address);
	await cancelPairing();
	const grant = await requestDeviceGrant(server, await deviceName());
	await replaceAttempt({
		...grant,
		server,
		state: randomValue(),
		started: Date.now()
	});
}

export async function openSignIn(address: string) {
	const server = serverAddress(address);
	if (isHttpServer(server)) throw new Error('Browser sign-in requires HTTPS.');
	const verifier = randomValue();
	const state = randomValue();
	const challenge = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
	const url = new URL(server + '/connect');
	url.search = new URLSearchParams({
		response_type: 'code',
		client_id: appConnectClient,
		redirect_uri: CALLBACK,
		code_challenge: base64url(challenge),
		code_challenge_method: 'S256',
		state,
		name: await deviceName()
	}).toString();
	await replaceAttempt({
		server,
		state,
		started: Date.now(),
		verifier
	});
	try {
		await Browser.open({ url: url.href });
	} catch (error) {
		await replaceAttempt(undefined, state);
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

async function exchange(server: string, verifier: string, code: string) {
	if (isHttpServer(serverAddress(server))) throw new StartAgain('Browser sign-in requires HTTPS.');
	const result = await appConnectRequest(server, 'token', {
		grant_type: 'authorization_code',
		redirect_uri: CALLBACK,
		code_verifier: verifier,
		code
	});
	const data = parseAppConnectResponse(result);
	if (result.status === 400 && isJsonType(result.type))
		throw new StartAgain(
			uiText('The sign-in code was refused or expired. Start browser sign-in again.')
		);
	if (result.status !== 200 || !data)
		throw new Error(
			uiText('Could not reach the DroppedNeedle token endpoint. Check the connection and retry.')
		);
	return appConnectToken(data);
}

export function watchSignIn(
	connected: (session: Session) => void,
	failed: (cause: unknown, retryable: boolean) => void,
	checking: (server: string) => void,
	challenge: (server: string, details: DeviceChallenge, reconnecting?: boolean) => void
) {
	let closed = false;
	let verifying: string | undefined;
	let timer: ReturnType<typeof setTimeout> | undefined;
	function schedule(pending: DeviceAttempt) {
		if (closed) return;
		clearTimeout(timer);
		timer = setTimeout(
			() => void retry(),
			Math.max(0, Math.min(pending.nextPollAt, pending.expiresAt) - Date.now())
		);
	}
	async function takeDeviceToken(pending: DeviceAttempt) {
		const nextPollAt = Date.now() + pending.interval;
		if (
			!(await ifCurrent(pending.state, () => writeSecret(PENDING, { ...pending, nextPollAt }))) ||
			closed
		)
			return;
		let response: Awaited<ReturnType<typeof pollDeviceGrant>>;
		try {
			response = await pollDeviceGrant(pending.server, pending.deviceCode);
		} catch (error) {
			if (error instanceof StartAgain) throw error;
			await waitForDevice(pending, pending.interval * 2, true);
			return;
		}
		if (response.token) return response.token;
		await waitForDevice(pending, pending.interval + (response.slowDown ? 5_000 : 0));
	}
	async function waitForDevice(pending: DeviceAttempt, interval: number, reconnecting = false) {
		const next = { ...pending, interval, nextPollAt: Date.now() + interval };
		await ifCurrent(pending.state, async () => {
			await writeSecret(PENDING, next);
			schedule(next);
			showDeviceCode(pending, reconnecting);
		});
	}
	function showDeviceCode(pending: DeviceAttempt, reconnecting?: boolean) {
		if (!closed)
			challenge(
				pending.server,
				{ userCode: pending.userCode, verificationUrl: pending.verificationUrl },
				reconnecting
			);
	}
	async function finish(url?: string) {
		const pending = await readSecret<Pending | (Attempt & { key: JsonWebKey })>(PENDING);
		if (closed || !pending || verifying === pending.state) return;
		if (!('verifier' in pending || 'token' in pending || 'deviceCode' in pending)) {
			// Updates can still have an unfinished, pre-App Connect handoff.
			await replaceAttempt(undefined, pending.state);
			return;
		}
		const device = 'deviceCode' in pending;
		if (device && url) return;
		const reply = url ? callback(url, pending.state) : undefined;
		const savedCode = 'verifier' in pending ? pending.code : undefined;
		if (!fresh(pending)) {
			if (
				(await replaceAttempt(undefined, pending.state)) &&
				!closed &&
				(reply || savedCode || device || 'token' in pending)
			)
				failed(new StartAgain(uiText(expiredSignIn)), false);
			return;
		}
		if (!reply && !savedCode && !device && !('token' in pending)) return;
		verifying = pending.state;
		try {
			if (device) {
				const current = await ifCurrent(pending.state, async () => {
					showDeviceCode(pending);
				});
				if (!current || closed) return;
				if (Date.now() < pending.nextPollAt) {
					schedule(pending);
					return;
				}
			}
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
				if (device) {
					const issued = await takeDeviceToken(pending);
					if (!issued) return;
					token = issued;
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
				}
				// Codes are single-use. A profile retry (including after restart) uses the
				// issued token in secure storage, never a second trade of the same code.
				const approved: Pending = {
					server: pending.server,
					started: device ? Date.now() : pending.started,
					state: pending.state,
					token
				};
				if (!(await ifCurrent(pending.state, () => writeSecret(PENDING, approved)))) {
					await revokeToken(pending.server, token);
					return;
				}
				if (closed) return;
				if (device) checking(pending.server);
			}
			const session = await verifyToken(pending.server, token);
			await ifCurrent(pending.state, async () => {
				if (closed) return;
				if (!device && !fresh(pending)) throw new StartAgain(uiText(expiredSignIn));
				await saveSession(session);
				await removeSecret(PENDING);
				if (!closed) connected(session);
			});
		} catch (error) {
			const terminal =
				error instanceof StartAgain ||
				(error instanceof DnError && error.status === 401 && error.code === 'UNAUTHORIZED');
			if (terminal) {
				if ((await replaceAttempt(undefined, pending.state)) && !closed) failed(error, false);
			} else {
				await ifCurrent(pending.state, async () => {
					if (!closed) failed(error, true);
				});
			}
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
	const resume = Capacitor.isNativePlatform()
		? App.addListener('resume', () => void resumeDeviceSignIn())
		: null;
	if (listener) {
		void listener
			.then(async () => {
				const launch = await App.getLaunchUrl();
				await retry(launch?.url);
				if (launch?.url) await resumeDeviceSignIn();
			})
			.catch((error) => {
				if (!closed) failed(error, false);
			});
	}
	// A stale launch URL must not suppress a saved device grant after a cold start.
	async function resumeDeviceSignIn() {
		try {
			const pending = await readSecret<Pending>(PENDING);
			if (pending && 'deviceCode' in pending) await retry();
		} catch (error) {
			if (!closed) failed(error, false);
		}
	}
	return {
		retry: () => retry(),
		stop() {
			closed = true;
			clearTimeout(timer);
			void listener?.then((handle) => handle.remove()).catch(() => {});
			void resume?.then((handle) => handle.remove()).catch(() => {});
		}
	};
}
