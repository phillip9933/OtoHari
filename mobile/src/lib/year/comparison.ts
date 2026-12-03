import type { YearReview } from './review';

interface Metric {
	label: string;
	first: number | null;
	second: number | null;
	difference: number | null;
}

function minutes(review: YearReview) {
	if (review.plays > 0 && review.plays_without_length >= review.plays) return null;
	return Math.round(review.listened_ms / 60_000);
}

function streak(review: YearReview) {
	const value = review.longest_streak?.days;
	return value !== undefined && Number.isSafeInteger(value) && value > 0 ? value : null;
}

export function compareTotals(first: YearReview, second: YearReview): Metric[] {
	function row(label: string, a: number | null, b: number | null): Metric {
		return { label, first: a, second: b, difference: a === null || b === null ? null : a - b };
	}
	const plays = row('Song plays', first.plays, second.plays);
	if (first.state === 'too_few_plays' || second.state === 'too_few_plays') return [plays];
	return [
		plays,
		row('Estimated listening minutes', minutes(first), minutes(second)),
		row('Artists', first.artists, second.artists),
		row('Listening days', first.days_played, second.days_played),
		row('Longest streak (days)', streak(first), streak(second))
	];
}

export function calendarDay(iso: string, year: number) {
	if (typeof iso !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(iso)) return null;
	const day = new Date(iso + 'T00:00:00Z');
	return day.getUTCFullYear() === year && day.toISOString().slice(0, 10) === iso ? day : null;
}

interface MonthValue {
	plays: number | null;
	through: Date | null;
}

export function compareMonths(first: YearReview, second: YearReview) {
	const totals = [first, second].map((review): MonthValue[] => {
		if (review.state === 'too_few_plays' || review.months.length !== 12) return [];
		const partial = review.state === 'in_progress';
		const end = partial ? calendarDay(review.last_day, review.year) : null;
		if (partial && !end) return [];
		return review.months.map((plays, month) => ({
			plays: end && month > end.getUTCMonth() ? null : plays,
			through: end && month === end.getUTCMonth() ? end : null
		}));
	});
	if (totals.some((months) => months.length !== 12)) return [];
	return totals[0].map((a, month) => ({ month, values: [a, totals[1][month]] }));
}

/** Like-for-like play counts when one recap still has an unfinished month. */
export function matchedMonths(rows: ReturnType<typeof compareMonths>) {
	const cutoff = rows.findIndex((row) =>
		row.values.some((point) => point.through || point.plays === null)
	);
	if (cutoff < 1) return null;
	const totals = [0, 0];
	for (const row of rows.slice(0, cutoff))
		row.values.forEach((point, index) => {
			totals[index] += point.plays ?? 0;
		});
	return { month: rows[cutoff - 1].month, totals };
}
