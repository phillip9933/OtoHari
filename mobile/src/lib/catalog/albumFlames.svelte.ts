import { SvelteSet } from 'svelte/reactivity';
import { postJson, type Session } from '../connection';
import {
	popularityTiers,
	type RecordingCounts,
	type TrackPopularityFlames
} from './trackPopularity';

const mbid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function albumFlames(
	session: () => Session,
	recordings: () => (string | null | undefined)[],
	mode: () => TrackPopularityFlames | undefined,
	ready: () => boolean
) {
	const ids = $derived(
		[
			...new SvelteSet(recordings().flatMap((id) => (id && mbid.test(id) ? [id.toLowerCase()] : [])))
		].sort()
	);
	const enabled = $derived(
		!!mode() && mode() !== 'off' && ready() && ids.length > 0 && ids.length <= 1000
	);
	let counts = $state.raw<Record<string, RecordingCounts>>({});
	$effect(() => {
		counts = {};
		if (!enabled) return;
		const request = new AbortController();
		void postJson<{ recordings: Record<string, RecordingCounts> }>(
			session(),
			'/api/v3/albums/track-popularity',
			{ recording_mbids: ids },
			request.signal
		)
			.then((result) => {
				const values = result?.recordings;
				if (!request.signal.aborted && values && typeof values === 'object' && !Array.isArray(values))
					counts = values;
			})
			.catch(() => {
				/* Albums remain playable without popularity data. */
			});
		return () => request.abort();
	});
	const tiers = $derived(popularityTiers(ids, counts, enabled ? (mode() ?? 'off') : 'off'));
	return {
		get tiers() {
			return enabled ? tiers : undefined;
		}
	};
}
