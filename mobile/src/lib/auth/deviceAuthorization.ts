import { apiAddress, isHttpServer, serverAddress } from '../connection';
import { uiText } from '../i18n';
import { isJsonType, readSmallResponse } from '../readSmallResponse';

export const appConnectClient = 'otohari';
const requestFailure = 'Could not reach your DroppedNeedle server. Check the connection and retry.';
const invalidResponse = 'Your server returned an invalid device sign-in response.';
export const expiredSignIn = 'This sign-in has expired. Start again.';

export class StartAgain extends Error {}

export type DeviceChallenge = { userCode: string; verificationUrl: string };
export type DeviceGrant = DeviceChallenge & {
	deviceCode: string;
	expiresAt: number;
	interval: number;
	nextPollAt: number;
};

export function appConnectRequest(
	server: string,
	operation: 'device' | 'token',
	params: Record<string, string>
) {
	return readSmallResponse(
		server,
		apiAddress(server, '/api/v3/auth/app-connect/' + operation),
		'',
		'auth',
		undefined,
		{
			method: 'POST',
			contentType: 'application/x-www-form-urlencoded',
			body: new URLSearchParams({
				client_id: appConnectClient,
				...params
			}).toString()
		}
	);
}

export function parseAppConnectResponse(result: Awaited<ReturnType<typeof appConnectRequest>>) {
	if (!isJsonType(result.type)) return null;
	try {
		return JSON.parse(result.data ?? 'null');
	} catch {
		return null;
	}
}

export function appConnectToken(data: ReturnType<typeof parseAppConnectResponse>): string {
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
	return data.access_token;
}

function verificationUrl(server: string, value: unknown) {
	if (typeof value !== 'string' || !value) throw new StartAgain(uiText(invalidResponse));
	const base = new URL(server + '/');
	let url: URL;
	try {
		url = new URL(value, base);
	} catch {
		throw new StartAgain(uiText(invalidResponse));
	}
	if (
		url.origin !== base.origin ||
		url.username ||
		url.password ||
		url.hash ||
		!url.pathname.startsWith(base.pathname) ||
		/%(?:2f|5c)/i.test(url.pathname)
	)
		throw new StartAgain(uiText(invalidResponse));
	return url.href;
}

export async function requestDeviceGrant(address: string, name: string): Promise<DeviceGrant> {
	const server = serverAddress(address);
	if (isHttpServer(server)) throw new StartAgain(uiText('Browser sign-in requires HTTPS.'));
	const result = await appConnectRequest(server, 'device', { name });
	if (result.status >= 500) throw new Error(uiText(requestFailure));
	if (result.status !== 200)
		throw new StartAgain(
			uiText('Your server refused device sign-in. Check its Connect Apps settings.')
		);
	const data = parseAppConnectResponse(result);
	if (
		typeof data?.device_code !== 'string' ||
		!/^[\x21-\x7e]{1,512}$/.test(data.device_code) ||
		typeof data.user_code !== 'string' ||
		!/^[A-Za-z0-9 -]{1,64}$/.test(data.user_code) ||
		!Number.isSafeInteger(data.expires_in) ||
		data.expires_in < 1 ||
		(data.interval !== undefined && (!Number.isSafeInteger(data.interval) || data.interval < 1))
	)
		throw new StartAgain(uiText(invalidResponse));
	const verification = verificationUrl(server, data.verification_uri);
	const complete = data.verification_uri_complete;
	const interval = Math.min(data.interval ?? 5, data.expires_in, 86400) * 1_000;
	const now = Date.now();
	return {
		deviceCode: data.device_code,
		userCode: data.user_code,
		verificationUrl: complete === undefined ? verification : verificationUrl(server, complete),
		expiresAt: now + Math.min(data.expires_in, 86400) * 1_000,
		interval,
		nextPollAt: now + interval
	};
}

export async function pollDeviceGrant(server: string, code: string) {
	if (isHttpServer(serverAddress(server))) throw new StartAgain(uiText(invalidResponse));
	const result = await appConnectRequest(server, 'token', {
		grant_type: 'urn:ietf:params:oauth:grant-type:device_code',
		device_code: code
	});
	const data = parseAppConnectResponse(result);
	if (result.status === 200) return { token: appConnectToken(data) };
	if (result.status === 429 || data?.error === 'slow_down') return { slowDown: true };
	if (result.status >= 500) throw new Error(uiText(requestFailure));
	switch (data?.error) {
		case 'authorization_pending':
			return {};
		case 'access_denied':
			throw new StartAgain(uiText('Device sign-in was declined on your server.'));
		case 'expired_token':
		case 'invalid_grant':
			throw new StartAgain(uiText(expiredSignIn));
		default:
			throw new StartAgain(uiText('Your server refused device sign-in. Start again.'));
	}
}
