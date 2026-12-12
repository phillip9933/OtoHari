// Inspect the original path before URL normalization can remove dot segments.
export function safeApiPath(address: string) {
	const path = address.split('?', 1)[0];
	return (
		!address.includes('#') &&
		!path.includes('\\') &&
		!/(?:^|\/)\.{1,2}(?:\/|$)|%(?:2e|2f|5c)|[\r\n\t]/i.test(path)
	);
}
