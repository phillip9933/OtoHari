import { uiText, tr } from '../i18n';
import type { BrowseItem, Category } from './libraryBrowse';
import { foldSearchText, type BrowseFilters } from './trackFilters';
import { availabilityLabels, type Availability } from '../offline/library';

const fields = {
	title: 'Name',
	artist: 'Artist',
	album: 'Album',
	genre: 'Genre',
	year: 'Release year',
	tracks: 'Track count',
	albums: 'Album count'
} as const;
type Field = keyof typeof fields;
const operators = {
	contains: 'contains',
	is: 'is',
	isNot: 'is not',
	atLeast: 'At least',
	atMost: 'At most'
} as const;
type Operator = keyof typeof operators;
export type BrowseRule = { field: Field; op: Operator; value: string };
export type BrowseRules = { match: 'all' | 'any'; rules: BrowseRule[] };

export const categoryFields: Record<Category, Field[]> = {
	Tracks: ['title', 'artist', 'album', 'genre', 'year'],
	Albums: ['title', 'artist', 'year'],
	Artists: ['title', 'albums'],
	Genres: ['title', 'tracks'],
	Playlists: ['title', 'tracks']
};
export const fieldLabel = (field: Field) => uiText(fields[field]);
export const operatorLabel = (op: Operator) => uiText(operators[op]);
export const numericField = (field: Field) => ['year', 'tracks', 'albums'].includes(field);
export function ruleOperators(field: Field): Operator[] {
	return numericField(field) ? ['is', 'atLeast', 'atMost'] : ['contains', 'is', 'isNot'];
}
export function matchesBrowseRules(item: BrowseItem, group: BrowseRules) {
	function matches({ field, op, value }: BrowseRule) {
		let actual: number | string | null | undefined;
		switch (field) {
			case 'title':
				actual = item.title;
				break;
			case 'artist':
				actual =
					item.track?.artist ??
					item.album?.artist ??
					item.localTracks?.[0]?.albumArtist ??
					item.localTracks?.[0]?.artist;
				break;
			case 'album':
				actual = item.track?.album;
				break;
			case 'genre':
				actual = item.track?.genre;
				break;
			case 'year':
				actual = item.year ?? item.album?.year;
				break;
			case 'albums':
			case 'tracks':
				actual = item.count ?? item.artist?.album_count;
				break;
		}
		if (actual == null || actual === '') return false;
		if (typeof actual === 'number') {
			const n = Number(value);
			return op === 'atLeast' ? actual >= n : op === 'atMost' ? actual <= n : actual === n;
		}
		const text = foldSearchText(actual),
			needle = foldSearchText(value.trim());
		return op === 'contains'
			? text.includes(needle)
			: op === 'is'
				? text === needle
				: text !== needle;
	}
	return group.match === 'all' ? group.rules.every(matches) : group.rules.some(matches);
}

export function ratingFormatLabels(
	f: Pick<BrowseFilters, 'rating' | 'ratingMode' | 'formats' | 'formatMode'>
) {
	return [
		f.rating
			? [
					uiText(f.ratingMode === 'at_most' ? 'At most' : 'At least'),
					f.rating,
					uiText(f.rating === 1 ? 'star' : 'stars')
				].join(' ')
			: '',
		f.formats.length
			? uiText(f.formatMode === 'without' ? 'Without' : 'With') +
				' ' +
				f.formats.join(', ').toUpperCase()
			: ''
	].filter(Boolean);
}

export function appliedBrowseLabels(f: BrowseFilters, availability: Availability) {
	const rules = f.smart;
	return [
		f.favorites ? uiText('Favorites only') : '',
		availability !== 'all' ? uiText(availabilityLabels[availability]) : '',
		...ratingFormatLabels(f),
		f.q.trim() ? uiText('Search') + ' “' + f.q.trim() + '”' : '',
		rules?.rules
			.map((r) => {
				if (!numericField(r.field))
					return fieldLabel(r.field) + ' ' + operatorLabel(r.op) + ' “' + r.value + '”';
				const comparison = r.op === 'atLeast' ? '≥' : r.op === 'atMost' ? '≤' : '=';
				return [fieldLabel(r.field), comparison, r.value].join(' ');
			})
			.join(rules.match === 'all' ? tr(' AND ', ' かつ ') : tr(' OR ', ' または '))
	].filter((s): s is string => !!s);
}
