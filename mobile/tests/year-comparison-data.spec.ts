import { expect, test } from '@playwright/test';
import { compareMonths, compareTotals, matchedMonths } from '../src/lib/year/comparison';
import type { YearReview } from '../src/lib/year/review';

function recap(year: number, patch: Partial<YearReview> = {}): YearReview {
	return {
		year,
		state: 'complete',
		zone: 'Asia/Tokyo',
		first_day: year + '-01-01',
		last_day: year + '-12-31',
		plays: 100,
		artists: 10,
		days_played: 20,
		listened_ms: 6_000_000,
		plays_without_length: 0,
		longest_streak: { days: 12, first_day: year + '-01-01', last_day: year + '-01-12' },
		top_songs: [],
		top_artists: [],
		top_albums: [],
		months: Array.from({ length: 12 }, (_, month) => month + 1),
		busiest_month: null,
		first_play: null,
		busiest_day: null,
		new_artists: null,
		...patch
	};
}

test('recap differences run from the second year to the first and use the displayed minutes', () => {
	const current = recap(2032, { plays: 125, listened_ms: 6_031_000 });
	const previous = recap(2028, { artists: 17, listened_ms: 6_029_000 });
	const rows = compareTotals(current, previous);
	expect(rows.find((item) => item.label === 'Song plays')?.difference).toBe(25);
	expect(rows.find((item) => item.label === 'Artists')?.difference).toBe(-7);
	expect(rows.find((item) => item.label === 'Listening days')?.difference).toBe(0);
	expect(rows.find((item) => item.label === 'Estimated listening minutes')).toMatchObject({
		first: 101,
		second: 100,
		difference: 1
	});
});

test('an unmeasured listening time or missing streak does not become zero or a delta', () => {
	const unknown = recap(2028, { plays_without_length: 100, listened_ms: 0, longest_streak: null });
	const rows = compareTotals(unknown, recap(2024));
	for (const label of ['Estimated listening minutes', 'Longest streak (days)']) {
		expect(rows.find((item) => item.label === label)).toMatchObject({
			first: null,
			difference: null
		});
	}
});

test('monthly comparisons retain actual zero plays and distinguish future months and a leap-day cutoff', () => {
	const partial = recap(2032, {
		state: 'in_progress',
		last_day: '2032-02-29',
		months: [0, 40, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
	});
	const previous = recap(2024);
	const series = compareMonths(partial, previous);
	expect(series).toHaveLength(12);
	expect(series[0].values[0]).toEqual({ plays: 0, through: null });
	expect(series[1].values[0]).toEqual({ plays: 40, through: new Date('2032-02-29T00:00:00Z') });
	expect(series[2].values).toEqual([
		{ plays: null, through: null },
		{ plays: 3, through: null }
	]);
	expect(compareMonths(previous, partial)[11].values[1].plays).toBeNull();
	expect(compareMonths({ ...partial, last_day: '2032-02-31' }, previous)).toEqual([]);
	expect(compareMonths(partial, { ...previous, months: [] })).toEqual([]);
});

test('the same completed months can be compared before an in-progress year is finished', () => {
	const june = recap(2031, {
		state: 'in_progress',
		last_day: '2031-06-20',
		months: [2, 3, 4, 5, 6, 80, 0, 0, 0, 0, 0, 0]
	});
	const full = recap(2028);
	expect(matchedMonths(compareMonths(june, full))).toEqual({ month: 4, totals: [20, 15] });
	expect(matchedMonths(compareMonths(full, june))).toEqual({ month: 4, totals: [15, 20] });
	expect(matchedMonths(compareMonths({ ...june, last_day: '2031-01-18' }, full))).toBeNull();
	expect(matchedMonths(compareMonths(full, full))).toBeNull();
	expect(matchedMonths([])).toBeNull();
});
