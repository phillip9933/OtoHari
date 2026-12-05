import { uiText } from '../i18n';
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
export type BrowseRules = { match: 'all' | 'any'; rules: (BrowseRule | BrowseRules)[] };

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
export function matchesBrowseRules(item: BrowseItem, group: BrowseRules): boolean {
	function matches(node: BrowseRule | BrowseRules): boolean {
		if ('rules' in node) return matchesBrowseRules(item, node);
		const { field, op, value } = node;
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
		rules && browseRuleLabel(rules)
	].filter((s): s is string => !!s);
}

export function browseRuleLabel(node: BrowseRule | BrowseRules): string {
	if ('rules' in node)
		return node.rules
			.map((child) => {
				const label = browseRuleLabel(child);
				return 'rules' in child && child.rules.length > 1 ? '(' + label + ')' : label;
			})
			.join(' ' + uiText(node.match === 'all' ? 'AND' : 'OR') + ' ');
	if (!numericField(node.field))
		return fieldLabel(node.field) + ' ' + operatorLabel(node.op) + ' “' + node.value + '”';
	const comparison = node.op === 'atLeast' ? '≥' : node.op === 'atMost' ? '≤' : '=';
	return [fieldLabel(node.field), comparison, node.value].join(' ');
}
