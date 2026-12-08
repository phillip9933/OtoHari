// Install standard methods that older Android WebViews can lack before the app mounts.
if (typeof Array.prototype.at !== 'function') {
	Object.defineProperty(Array.prototype, 'at', {
		configurable: true,
		writable: true,
		value: function at(this: ArrayLike<unknown>, index: number) {
			const length = Math.min(Number.MAX_SAFE_INTEGER, Math.max(0, Math.trunc(+this.length) || 0));
			const offset = Math.trunc(+index) || 0;
			const position = offset < 0 ? length + offset : offset;
			return position >= 0 && position < length ? this[position] : undefined;
		}
	});
}

export function secureRandomId() {
	// Use the system random source on WebViews that lack randomUUID.
	const bytes = crypto.getRandomValues(new Uint8Array(16));
	bytes[6] = (bytes[6] & 15) | 64;
	bytes[8] = (bytes[8] & 63) | 128;
	const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
	return [
		hex.slice(0, 8),
		hex.slice(8, 12),
		hex.slice(12, 16),
		hex.slice(16, 20),
		hex.slice(20)
	].join('-');
}

if (globalThis.isSecureContext && globalThis.crypto && typeof crypto.randomUUID !== 'function') {
	Object.defineProperty(crypto, 'randomUUID', {
		configurable: true,
		writable: true,
		value: secureRandomId
	});
}
