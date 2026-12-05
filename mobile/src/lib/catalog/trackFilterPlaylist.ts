import { libraryFilter } from '../boards/filteredSections';
import type { Session } from '../connection';
import {
	availabilityLabels,
	availableTracks,
	matchesAvailability,
	type Availability
} from '../offline/library';
import { offlineInventory } from '../offline/media';
import type { PlayerTrack } from '../player';
import {
	availabilityRules,
	categoryFields,
	matchesBrowseRules,
	ruleOperators,
	type BrowseRules
} from './browseRules';
import { localSong } from './catalog';
import { trackPages } from './libraryQueue';
import {
	deviceTrackOrder,
	matchesDeviceTrack,
	requestFilters,
	type BrowseFilters
} from './trackFilters';

export type TrackFilter = { filters: BrowseFilters; availability: Availability };

export function normalizeTrackFilter(source: TrackFilter): TrackFilter {
	const { filters, availability } = source;
	let nodes = 0;
	function validate(group: BrowseRules, depth: number) {
		if (depth > 8 || !['all', 'any'].includes(group.match) || !Array.isArray(group.rules))
			throw Error('Invalid track filter group.');
		for (const rule of group.rules) {
			if (++nodes > 256) throw Error('This track filter has too many rules.');
			if ('rules' in rule) validate(rule, depth + 1);
			else if (
				!categoryFields.Tracks.includes(rule.field) ||
				!ruleOperators(rule.field).includes(rule.op) ||
				typeof rule.value !== 'string' ||
				!rule.value.trim() ||
				rule.value.length > 150 ||
				(rule.field === 'availability' && !Object.hasOwn(availabilityLabels, rule.value))
			)
				throw Error('Invalid track filter rule.');
		}
	}
	if (!Object.hasOwn(availabilityLabels, availability)) throw Error('Invalid track availability.');
	if (filters.smart) validate(filters.smart, 0);
	const normalized = libraryFilter({ ...filters, kind: 'songs' });
	return {
		filters: {
			q: filters.q.trim(),
			smart: filters.smart,
			sort: normalized.sort,
			order: filters.order === 'desc' ? 'desc' : 'asc',
			favorites: normalized.favorites,
			formats: normalized.formats,
			formatMode: normalized.formatMode,
			rating: normalized.rating,
			ratingMode: normalized.ratingMode
		},
		availability
	};
}

export function usesDeviceInventory(filter: TrackFilter) {
	return filter.availability !== 'all' || availabilityRules(filter.filters.smart).length > 0;
}

export function sharedFilterRating({ filters, availability }: TrackFilter) {
	return availability === 'all' &&
		!filters.q.trim() &&
		!filters.favorites &&
		!filters.formats.length &&
		!filters.smart?.rules.length &&
		filters.ratingMode === 'at_least' &&
		filters.rating > 0
		? filters.rating
		: undefined;
}

export async function readTrackFilter(
	session: Session,
	{ filters, availability }: TrackFilter,
	limit: number,
	signal: AbortSignal,
	local?: PlayerTrack[],
	onPage?: (tracks: PlayerTrack[]) => void
) {
	const inventory = usesDeviceInventory({ filters, availability })
		? await offlineInventory(session)
		: undefined;
	signal.throwIfAborted();
	function matches(track: PlayerTrack) {
		return (
			!filters.smart ||
			matchesBrowseRules(
				{ id: track.id, title: track.title, subtitle: track.artist, track, year: track.year },
				filters.smart,
				(value) => !!inventory && matchesAvailability(inventory, track.id, value as Availability)
			)
		);
	}
	const device =
		local ??
		(availability !== 'all' && inventory ? availableTracks(inventory, availability) : undefined);
	if (device) {
		const matchesHere = device
			.filter(
				(t) =>
					(availability === 'all' ||
						(!!inventory && matchesAvailability(inventory, t.id, availability))) &&
					matchesDeviceTrack(t, filters) &&
					matches(t)
			)
			.sort(deviceTrackOrder(filters))
			.slice(0, limit);
		if (matchesHere.length) onPage?.(matchesHere);
		return matchesHere;
	}
	const tracks: PlayerTrack[] = [];
	for await (const page of trackPages(
		session,
		requestFilters(filters),
		signal,
		Math.min(limit, 200)
	)) {
		const batch = page.items
			.map((row) => localSong(row))
			.filter(matches)
			.slice(0, limit - tracks.length);
		tracks.push(...batch);
		if (batch.length) onPage?.(batch);
		if (tracks.length === limit) break;
	}
	return tracks;
}
