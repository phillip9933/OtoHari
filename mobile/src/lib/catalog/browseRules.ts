import { uiText } from '../i18n';
import type { BrowseItem, Category } from './libraryBrowse';
import { foldSearchText, type BrowseFilters } from './trackFilters';
import { availabilityLabels, type Availability } from '../offline/library';

const fields = {
	title: 'Name',
	format: 'Audio format',
	availability: 'Availability',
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
	Tracks: ['title', 'format', 'availability', 'artist', 'album', 'genre', 'year'],
	Albums: ['title', 'format', 'availability', 'artist', 'year'],
	Artists: ['title', 'availability', 'albums'],
	Genres: ['title', 'availability', 'tracks'],
	Playlists: ['title', 'availability', 'tracks']
};
export const fieldLabel = (field: Field) => uiText(fields[field]);
export const operatorLabel = (op: Operator) => uiText(operators[op]);
export const numericField = (field: Field) => ['year', 'tracks', 'albums'].includes(field);
export function ruleOperators(field: Field): Operator[] {
	if (field === 'format') return ['is', 'isNot'];
	if (field === 'availability') return ['is'];
	return numericField(field) ? ['is', 'atLeast', 'atMost'] : ['contains', 'is', 'isNot'];
}
export function matchesBrowseRules(
	item: BrowseItem,
	group: BrowseRules,
	available: (value: string) => boolean
): boolean {
	function matches(node: BrowseRule | BrowseRules): boolean {
		if ('rules' in node) return matchesBrowseRules(item, node, available);
		const { field, op, value } = node;
		let actual: number | string | null | undefined;
		switch (field) {
			case 'availability':
				return available(value);
			case 'format': {
				const formats = item.localTracks?.flatMap((t) => (t.format ? [t.format] : [])) ?? [
					item.track?.format ?? item.album?.format
				];
				return formats.some(
					(format) => !!format && (format.toLowerCase() === value.toLowerCase()) === (op === 'is')
				);
			}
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
	if (node.field === 'availability') return uiText(availabilityLabels[node.value as Availability]);
	if (node.field === 'format')
		return fieldLabel(node.field) + ' ' + operatorLabel(node.op) + ' ' + node.value.toUpperCase();
	if (!numericField(node.field))
		return fieldLabel(node.field) + ' ' + operatorLabel(node.op) + ' “' + node.value + '”';
	const comparison = node.op === 'atLeast' ? '≥' : node.op === 'atMost' ? '≤' : '=';
	return [fieldLabel(node.field), comparison, node.value].join(' ');
}

// Simple format and availability filters can use the existing DN query and device library paths.
export function editableBrowseRules(
	filters: BrowseFilters,
	availability: Availability
): BrowseRules | undefined {
	const parts: (BrowseRules | BrowseRule)[] = [];
	if (filters.formats.length) {
		const formats: BrowseRule[] = filters.formats.map((value) => ({
			field: 'format',
			op: filters.formatMode === 'without' ? 'isNot' : 'is',
			value
		}));
		parts.push(
			formats.length === 1
				? formats[0]
				: { match: filters.formatMode === 'without' ? 'all' : 'any', rules: formats }
		);
	}
	if (availability !== 'all') parts.push({ field: 'availability', op: 'is', value: availability });
	if (!parts.length) return filters.smart;
	if (filters.smart) parts.push(filters.smart);
	if (parts.length === 1 && 'rules' in parts[0]) return parts[0];
	return { match: 'all', rules: parts };
}

export function splitBrowseRules(group?: BrowseRules): {
	smart?: BrowseRules;
	formats: string[];
	formatMode: BrowseFilters['formatMode'];
	availability: Availability;
} {
	const result = {
		smart: group,
		formats: [] as string[],
		formatMode: 'with' as BrowseFilters['formatMode'],
		availability: 'all' as Availability
	};
	if (!group?.rules.length) return result;
	const first = group.rules[0];
	if (!('rules' in first) && first.field === 'availability' && group.rules.length === 1) {
		result.availability = first.value as Availability;
		result.smart = undefined;
	} else if (
		!('rules' in first) &&
		first.field === 'format' &&
		(group.rules.length === 1 || group.match === (first.op === 'is' ? 'any' : 'all')) &&
		group.rules.every(
			(rule) => !('rules' in rule) && rule.field === 'format' && rule.op === first.op
		)
	) {
		result.formats = group.rules.flatMap((rule) => ('value' in rule ? [rule.value] : []));
		result.formatMode = first.op === 'isNot' ? 'without' : 'with';
		result.smart = undefined;
	}
	return result;
}
export function availabilityRules(group?: BrowseRules): string[] {
	return (
		group?.rules.flatMap((rule) =>
			'rules' in rule ? availabilityRules(rule) : rule.field === 'availability' ? [rule.value] : []
		) ?? []
	);
}
