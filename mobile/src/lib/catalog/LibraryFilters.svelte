<script lang="ts">
	import { Heart, Star, SlidersHorizontal, ArrowLeft } from '@lucide/svelte';
	import BrowseRuleEditor from './BrowseRuleEditor.svelte';

	import { uiText } from '../i18n';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { getJson, type Session } from '../connection';
	import { errorMessage, path } from './catalog';
	import type { Category, BrowseFilters } from './libraryBrowse';
	import type { Availability } from '../offline/library';
	import LibraryAvailability from './LibraryAvailability.svelte';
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
	} = $props();
	const ratingModes = ['at_least', 'at_most'] as const;
	let more = $state(false);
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
	<div class="options" hidden={!more}>
		<button class="text-button more" onclick={() => (more = false)}
			><ArrowLeft size={17} />{uiText('Filter options')}</button
		>
		<h3>{uiText('More filters')}</h3>
		<LibraryAvailability value={availability} onchange={chooseAvailability} />
		{#if rated}
			<div class="fields">
				<strong>{uiText('Formats')}</strong>
				{#if error}<p role="alert">{error}</p>
					<button class="secondary" onclick={() => attempt++}>{uiText('Retry formats')}</button>
				{:else if opening}<small>{uiText('Loading formats…')}</small
					>{:else}{#each options as format (format)}<label class="check"
							><input
								type="checkbox"
								checked={filters.formats.includes(format)}
								onchange={(e) =>
									change({
										formats: e.currentTarget.checked
											? [...filters.formats, format]
											: filters.formats.filter((x) => x !== format)
									})}
							/>{format.toUpperCase()}</label
						>{/each}{/if}
				<label
					>{uiText('Selected formats')}<InlineChoice selected={filters.formatMode}
						><select
							value={filters.formatMode}
							onchange={(e) =>
								change({ formatMode: e.currentTarget.value as BrowseFilters['formatMode'] })}
							><option value="with">{uiText('With')}</option><option value="without"
								>{uiText('Without')}</option
							></select
						></InlineChoice
					></label
				>
			</div>
		{/if}
		{#if onsave}<button class="text-button more" onclick={onsave}
				>{uiText('Save filters as section')}</button
			>{/if}
	</div>
	<div class="options" hidden={more}>
		<h3>{uiText('Filter options')}</h3>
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
		{#key filters.smart}<BrowseRuleEditor
				{category}
				value={filters.smart}
				apply={(smart) => change({ smart })}
			/>{/key}
		<button
			class="text-button more"
			onclick={() => {
				more = true;
				attempt++;
			}}><SlidersHorizontal size={17} />{uiText('More filters')}</button
		>
	</div>
</div>

<style>
	.options:not([hidden]) {
		display: grid;
		gap: 0.55rem;
	}
	.filters,
	.fields {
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
	.favorite input {
		appearance: none;
		flex: none;
		width: 2.55rem;
		height: 1.5rem;
		padding: 2px;
		margin: 0;
		border-radius: 1rem;
		border: 1px solid var(--line);
		background: var(--raised);
		cursor: pointer;
	}
	.favorite input::before {
		display: block;
		content: '';
		width: 1.05rem;
		height: 1.05rem;
		border-radius: 50%;
		background: var(--muted);
	}
	.favorite input:checked {
		background: var(--accent);
	}
	.favorite input:checked::before {
		margin-inline-start: auto;
		background: var(--on-accent);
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
	.check {
		display: flex;
		align-items: center;
		min-height: 44px;
		gap: 0.5rem;
	}
</style>
