const cacheKey = 'otohari.android.installed-release-notes.v1';
const day = 24 * 60 * 60 * 1000;

function cachedNotes(tag: string): { notes: string; time: number } | null {
	try {
		const saved = JSON.parse(localStorage.getItem(cacheKey) || 'null');
		if (saved?.tag === tag && typeof saved.notes === 'string' && typeof saved.time === 'number') {
			return { notes: saved.notes.slice(0, 8000), time: saved.time };
		}
	} catch {
		// Notes can still be read when local storage is unavailable.
	}
	return null;
}

export async function installedReleaseNotes(version: string, signal: AbortSignal): Promise<string> {
	if (version.length > 80 || !/^\d+\.\d+\.\d+(?:-[a-z0-9.-]+)?$/i.test(version)) return '';
	const tag = 'android-v' + version;
	const cached = cachedNotes(tag);
	if (cached && Date.now() - cached.time < day) return cached.notes;
	let notes: string;
	try {
		const response = await fetch(
			'https://api.github.com/repos/phillip9933/OtoHari/releases/tags/' + encodeURIComponent(tag),
			{ credentials: 'omit', redirect: 'error', referrerPolicy: 'no-referrer', signal }
		);
		if (response.status === 404) return '';
		if (!response.ok) throw new Error('Release lookup failed');
		const release = await response.json();
		if (
			release.tag_name !== tag ||
			release.draft ||
			(release.body !== null && typeof release.body !== 'string')
		)
			throw new Error('Unexpected release');
		notes = (release.body ?? '').trim().slice(0, 8000);
	} catch (error) {
		if (cached) return cached.notes;
		throw error;
	}
	try {
		localStorage.setItem(cacheKey, JSON.stringify({ tag, notes, time: Date.now() }));
	} catch {
		// Keeping notes offline is optional.
	}
	return notes;
}
