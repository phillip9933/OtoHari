import { DnError, getJson, type Session } from '../connection';
import { uiText } from '../i18n';

export interface YearSummary {
	year: number;
	plays: number;
	state: 'complete' | 'in_progress' | 'too_few_plays';
}
export interface HomeRecap {
	year: number;
	years: YearSummary[];
}

export const validYear = (year: number) => Number.isInteger(year) && year >= 1 && year <= 9999;
export function validSummary(item: YearSummary) {
	return (
		item &&
		validYear(item.year) &&
		Number.isSafeInteger(item.plays) &&
		item.plays >= 0 &&
		['complete', 'in_progress', 'too_few_plays'].includes(item.state)
	);
}
export function reviewPath(year?: number) {
	const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
	return (
		'/api/v3/me/year-in-review' +
		(year === undefined ? '' : '/' + year) +
		(zone ? '?' + new URLSearchParams({ zone }) : '')
	);
}

export async function listReviewYears(
	session: Session,
	signal?: AbortSignal
): Promise<YearSummary[] | null> {
	try {
		const { years } = await getJson<{ years: YearSummary[] }>(session, reviewPath(), signal);
		if (!Array.isArray(years)) throw Error(uiText('DN returned an incomplete recap.'));
		const ordered = years.filter(validSummary).sort((a, b) => b.year - a.year);
		// Keep a generous archive of the newest recaps and retain only summary fields.
		return ordered
			.filter((item, index) => index === 0 || ordered[index - 1].year !== item.year)
			.slice(0, 50)
			.map(({ year, plays, state }) => ({ year, plays, state }));
	} catch (cause) {
		if (cause instanceof DnError && [404, 405, 501].includes(cause.status)) return null;
		throw cause;
	}
}

// Reopening Home should not recount the listener's history on every visit.
// A new login has a new Session. Also recheck on a change of listener, year or time zone.
const homeIndexes = new WeakMap<
	Session,
	{ scope: string; expires: number; offer: HomeRecap | null }
>();

export async function getHomeRecap(session: Session, owner: string, signal: AbortSignal) {
	const scope = JSON.stringify([
		owner,
		new Date().getFullYear(),
		Intl.DateTimeFormat().resolvedOptions().timeZone
	]);
	const saved = homeIndexes.get(session);
	if (saved?.scope === scope && Date.now() < saved.expires) return saved.offer;
	const years = await listReviewYears(session, signal);
	signal.throwIfAborted();
	const latest = years?.find((item) => item.state !== 'too_few_plays');
	const offer = years && latest ? { years, year: latest.year } : null;
	homeIndexes.set(session, { scope, expires: Date.now() + 15 * 60_000, offer });
	return offer;
}
