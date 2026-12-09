import { removeSecret, serverAddress, writeSecret } from '../connection';

function storageKey(address: string) {
	const server = serverAddress(address);
	if (!server.startsWith('https://')) throw new Error('Cloudflare Access requires HTTPS.');
	// Keep this key in sync with CloudflareAccess.java.
	return 'dn.mobile.cloudflare.' + server;
}

export async function saveCloudflareToken(address: string, clientId: string, clientSecret: string) {
	const key = storageKey(address);
	if (!/^[!-~]{1,256}$/.test(clientId) || !/^[!-~]{1,512}$/.test(clientSecret)) {
		throw new Error('Enter both Cloudflare Access values without spaces or line breaks.');
	}
	await writeSecret(key, { clientId, clientSecret });
}

export function forgetCloudflareToken(address: string) {
	return removeSecret(storageKey(address));
}
