import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { SvelteMap } from 'svelte/reactivity';
import { postJson, type Session } from '../connection';
import {
	confirmedFeedback,
	feedbackChanged,
	feedbackRows,
	feedbackScope,
	libraryFeedbackChanged,
	type FeedbackRecord
} from '../offline/feedbackStore';
import type { DetailInventory } from './detailInventory.svelte';

export function trackRatings(
	session: () => Session,
	ids: () => string[],
	active: () => boolean,
	device?: DetailInventory
) {
	const scope = $derived(feedbackScope(session()));
	let result = $state.raw<{ scope: string; values: Map<string, number> }>();
	$effect(() => {
		const account = session(),
			owner = scope,
			trackIds = ids();
		const offlineOnly = device?.inventory?.offlineOnly === true;
		if (!active() || !trackIds.length) return;
		let request: AbortController | undefined;
		async function load() {
			request?.abort();
			if (!navigator.onLine || offlineOnly || document.hidden) return;
			const { signal } = (request = new AbortController());
			const observed = new SvelteMap(
				(await feedbackRows(owner).catch(() => []))
					.filter((row) => row.field === 'rating')
					.map((row) => [row.id, row])
			);
			const values = new SvelteMap<string, number>();
			// DroppedNeedle caps a single lookup at 1,000 track IDs.
			for (let offset = 0; offset < trackIds.length && !signal.aborted; offset += 1000) {
				const batch = trackIds.slice(offset, offset + 1000);
				const response = await postJson<components['schemas']['RatingLookupResponse']>(
					account,
					'/api/v3/ratings/lookup',
					{ track_ids: batch },
					signal
				);
				if (!response?.tracks || typeof response.tracks !== 'object') return;
				for (const id of batch) {
					if (signal.aborted) return;
					const value = Object.hasOwn(response.tracks, id) ? response.tracks[id] : 0;
					if (!Number.isInteger(value) || value < 0 || value > 5) continue;
					const edit = observed.get(id);
					const rating = edit
						? Number(await confirmedFeedback(owner, id, 'rating', value, edit).catch(() => value))
						: value;
					values.set(id, rating);
				}
			}
			if (!signal.aborted) result = { scope: owner, values };
		}
		const refresh = () => void load().catch(() => {});
		const onServerEdit = (event: Event) => {
			if ((event as CustomEvent<string>).detail === owner) refresh();
		};
		const onDeviceEdit = (event: Event) => {
			const edit = (event as CustomEvent<FeedbackRecord>).detail;
			if (edit.scope !== owner || edit.field !== 'rating' || !trackIds.includes(edit.id)) return;
			const values = new SvelteMap(result?.scope === owner ? result.values : undefined);
			values.set(edit.id, Number(edit.value));
			result = { scope: owner, values };
			refresh();
		};
		window.addEventListener(libraryFeedbackChanged, onServerEdit);
		window.addEventListener(feedbackChanged, onDeviceEdit);
		window.addEventListener('online', refresh);
		document.addEventListener('visibilitychange', refresh);
		refresh();
		return () => {
			request?.abort();
			window.removeEventListener(libraryFeedbackChanged, onServerEdit);
			window.removeEventListener(feedbackChanged, onDeviceEdit);
			window.removeEventListener('online', refresh);
			document.removeEventListener('visibilitychange', refresh);
		};
	});
	return (id: string) =>
		(result?.scope === scope ? result.values.get(id) : undefined) ??
		device?.inventory?.byId.get(id)?.track.rating;
}
