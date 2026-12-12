<script lang="ts">
	import { Heart, Star } from '@lucide/svelte';
	import BrowseRuleEditor from './BrowseRuleEditor.svelte';

	import { tr, uiText } from '../i18n';
	import { editableBrowseRules, splitBrowseRules, type BrowseRules } from './browseRules';
	import { getJson, type Session } from '../connection';
	import { errorMessage, path } from './catalog';
	import type { Category, BrowseFilters } from './libraryBrowse';
	import type { Availability } from '../offline/library';

	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	type S = components['schemas'];
	let {
		session,
		category,
		filters,
		change,
		availability,
		chooseAvailability,
		local = false,
		localFormats = [],
		pending = $bindable(false),
		onplaylist,
		onsave
	}: {
		session: Session;
		category: Category;
		filters: BrowseFilters;
		change: (f: Partial<BrowseFilters>) => void;
		availability: Availability;
		chooseAvailability: (a: Availability) => void;
		local?: boolean;
		localFormats?: string[];
		onsave?: () => void;
		onplaylist?: () => void;
		pending?: boolean;
	} = $props();
	const ratingModes = ['at_least', 'at_most'] as const;
	const rules = $derived(editableBrowseRules(filters, availability));
	function applyRules(draft?: BrowseRules) {
		const { availability: scope, ...next } = splitBrowseRules(draft);
		change(next);
		if (scope !== availability) chooseAvailability(scope);
	}
	const rated = $derived(category === 'Tracks' || category === 'Albums');
	let options = $state<string[]>([]),
		error = $state(''),
		attempt = $state(0),
		opening = $state(false);
	$effect(() => {
		const n = attempt,
			offline = local,
			known = localFormats,
			kind = category,
			account = session;
		if (!n || !['Albums', 'Tracks'].includes(kind)) return;
		let active = true;
		const controller = new AbortController();
		error = '';
		opening = true;
		const read = offline
			? Promise.resolve(known)
			: kind === 'Albums'
				? getJson<S['AlbumFormatCounts']>(
						account,
						path('/api/v3/library/albums/formats'),
						controller.signal
					).then((r) => r.items.map((i) => i.format))
				: getJson<S['StatsView']>(account, path('/api/v3/library/stats'), controller.signal).then(
						(r) => Object.keys(r.format_breakdown)
					);
		void read
			.then(
				(r) => {
					if (active) options = [...r].sort();
				},
				(e) => {
					if (active) error = errorMessage(e);
				}
			)
			.finally(() => {
				if (active) opening = false;
			});
		return () => {
			active = false;
			controller.abort();
		};
	});
</script>

<div class="filters" data-surface="panel" role="group" aria-label={uiText('Collection filters')}>
	<div class="options">
		<h3>{uiText('Filter options')}</h3>
		{#if category === 'Artists'}
			<div class="artist-scope" role="group" aria-label={tr('Artist type', 'アーティストの種類')}>
				<button
					aria-pressed={filters.artistScope !== 'contributors'}
					onclick={() => change({ artistScope: 'album_artists' })}
				>{tr('Album Artists', 'アルバムアーティスト')}</button>
				<button
					aria-pressed={filters.artistScope === 'contributors'}
					onclick={() => change({ artistScope: 'contributors' })}
				>{tr('Contributors', '参加アーティスト')}</button>
			</div>
		{/if}
		{#if rated || category === 'Artists'}
			<label class="favorite"
				><span><Heart size={18} />{uiText('Favorites only')}</span>
				<input
					type="checkbox"
					role="switch"
					checked={filters.favorites}
					onchange={(e) => change({ favorites: e.currentTarget.checked })}
				/>
			</label>
		{/if}
		{#if rated}
			<div class="rating" role="group" aria-label={uiText('Your rating')}>
				<strong>{uiText('Your rating')}</strong>
				<div class="stars">
					{#each [1, 2, 3, 4, 5] as n (n)}
						<button
							aria-label={n + ' ' + uiText(n === 1 ? 'star' : 'stars')}
							aria-pressed={filters.rating === n}
							onclick={() => change({ rating: filters.rating === n ? 0 : n })}
							><Star size={20} fill={filters.rating >= n ? 'currentColor' : 'none'} /></button
						>
					{/each}
				</div>
				{#if filters.rating}
					<div class="range" role="group" aria-label={uiText('Rating range')}>
						<button class="reset-rating" onclick={() => change({ rating: 0 })}
							>{uiText('Any rating')}</button
						>
						{#each ratingModes as mode (mode)}
							<button
								aria-pressed={filters.ratingMode === mode}
								onclick={() => change({ ratingMode: mode })}
								>{uiText(mode === 'at_least' ? 'At least' : 'At most')}</button
							>
						{/each}
					</div>
				{/if}
			</div>
		{/if}
		{#key JSON.stringify(rules)}<BrowseRuleEditor
				{category}
				bind:pending
				value={rules}
				apply={applyRules}
				formats={options}
				formatError={error}
				loadingFormats={opening}
				loadFormats={() => {
					if (!attempt || error) attempt++;
				}}
			/>{/key}
		{#if onplaylist}<button class="text-button more" disabled={pending} onclick={onplaylist}>{uiText('Save as smart playlist')}</button>{/if}
		{#if onsave}<button class="text-button more" onclick={onsave}
				>{uiText('Save filters as section')}</button
			>{/if}
	</div>
</div>

<style>
	.options {
		display: grid;
		gap: 0.55rem;
	}
	.filters {
		display: grid;
		gap: 0.5rem;
	}
	.filters {
		min-width: 0;
		padding: 0.75rem var(--gap);
		border: 1px solid var(--line);
		border-radius: var(--radius);
		background: var(--surface);
	}
	h3 {
		margin: 0;
		font-size: 1rem;
	}
	.artist-scope {
		display: grid;
		grid-template-columns: repeat(2, minmax(0, 1fr));
		gap: 0.2rem;
		padding: 0.2rem;
		border: 1px solid var(--line);
		border-radius: var(--radius);
		background: var(--raised);
	}
	.artist-scope button {
		min-height: 44px;
		padding: 0.25rem 0.4rem;
		border-radius: calc(var(--radius) - 0.16rem);
	}
	.artist-scope button[aria-pressed='true'] {
		background: var(--accent);
		color: var(--on-accent);
	}
	.favorite,
	.favorite span,
	.more,
	.stars,
	.range {
		display: flex;
		align-items: center;
		gap: 0.5rem;
	}
	.favorite {
		justify-content: space-between;
		min-height: 48px;
	}
	.rating {
		display: flex;
		align-items: center;
		justify-content: space-between;
		flex-wrap: wrap;
		gap: 0.25rem;
	}
	.rating strong {
		font-weight: 500;
	}
	.stars,
	.range {
		gap: 0;
		flex-wrap: wrap;
	}
	.stars button {
		padding: 0.25rem;
		min-width: 44px;
		min-height: 44px;
		color: var(--accent);
	}
	.range {
		flex-basis: 100%;
		justify-content: flex-end;
	}
	.reset-rating {
		margin-inline-end: auto;
	}
	.range button {
		font-size: 0.875rem;
		padding: 0.3rem 0.6rem;
		border-radius: var(--radius);
		min-height: 44px;
	}
	.range button[aria-pressed='true'] {
		color: var(--accent);
		background: var(--raised);
	}
	.more {
		justify-self: start;
	}
	label {
		display: grid;
		min-width: 0;
		gap: 0.2rem;
	}
</style>
