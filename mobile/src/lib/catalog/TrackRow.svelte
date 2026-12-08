<script lang="ts" module>
	export function trackDuration(seconds: number) {
		return Math.floor(seconds / 60) + ':' + String(Math.floor(seconds % 60)).padStart(2, '0');
	}
</script>

<script lang="ts">
	import { tr, uiText } from '../i18n';
	import { useLibrarySelection, type LibraryChoice } from './librarySelection.svelte';
	import TrackFlame from './TrackFlame.svelte';
	import type { TrackPopularityTier } from './trackPopularity';
	import { Play, Star } from '@lucide/svelte';
	import { trackStatusLabels, trackStatusIcons, type TrackStatus } from './trackStatus';
	const statusId = $props.id();
	const selectable = useLibrarySelection();
	let {
		title,
		artist,
		position,
		albumRow = false,
		duration,
		showRating = false,
		rating,
		onplay,
		showFlames = false,
		popularity,
		availability,
		choice
	}: {
		title: string;
		artist: string;
		position: number;
		albumRow?: boolean;
		duration?: number | null;
		showRating?: boolean;
		rating?: number;
		onplay?: () => void;
		choice?: LibraryChoice;
		showFlames?: boolean;
		popularity?: TrackPopularityTier;
		availability?: TrackStatus;
	} = $props();
	const starCount = $derived(
		rating !== undefined && Number.isInteger(rating) && rating >= 1 && rating <= 5 ? rating : 0
	);
</script>

{#snippet clock()}
	{#if duration}<span class="length">{trackDuration(duration)}</span>{/if}
{/snippet}

{#snippet stars()}
	{#if showRating}
		<span class="rating" class:sr-only={!starCount} id={statusId + '-rating'}>
			{#each Array.from({ length: starCount }).keys() as index (index)}
				<Star size={12} fill="currentColor" aria-hidden="true" />
			{/each}
			<span class="sr-only"
				>{starCount
					? tr(starCount + ' out of 5 stars', '5つ星中' + starCount)
					: rating === 0
						? tr('Unrated', '未評価')
						: tr('Rating unavailable', '評価を取得できません')}</span
			>
		</span>
	{/if}
{/snippet}

{#snippet status()}
	{#if availability}
		{@const Icon = trackStatusIcons[availability]}
		<span class="availability" class:offline={availability === 'offline'} id={statusId}>
			<Icon size={13} aria-hidden="true" /><span class:sr-only={albumRow}
				>{uiText(trackStatusLabels[availability])}</span
			>
		</span>
	{/if}
{/snippet}

<button
	class:album-row={albumRow}
	class:with-flames={albumRow && showFlames}
	use:selectable={choice}
	disabled={!onplay}
	onclick={onplay}
	aria-describedby={[
		availability && statusId,
		showFlames && popularity && statusId + '-flame',
		showRating && statusId + '-rating'
	]
		.filter(Boolean)
		.join(' ') || undefined}
	aria-label={onplay ? 'Play ' + title : title + ', unavailable in your library'}
>
	{#if albumRow && showFlames}<TrackFlame id={statusId + '-flame'} tier={popularity} />{/if}
	<span class="index">{position}</span>
	{#if showFlames && !albumRow}<TrackFlame id={statusId + '-flame'} tier={popularity} />{/if}
	<span class="name">
		<strong>{title}</strong>
		<span class="track-meta">
			{#if albumRow}
				{@render clock()}
				{@render stars()}
				{@render status()}
			{/if}
			{#if artist || !onplay}
				<small>{artist}{#if !onplay} {uiText('· Unavailable in library')}{/if}</small>
			{/if}
		</span>
		{#if !albumRow}{@render status()}{/if}
	</span>
	{#if !albumRow}
		{@render clock()}
		{@render stars()}
		{#if onplay}<Play size={16} aria-hidden="true" />{/if}
	{/if}
</button>

<style>
	button {
		display: flex;
		align-items: center;
		gap: var(--gap);
		width: 100%;
		text-align: start;
		min-height: 3.6rem;
		padding: 0.45rem 0;
		background: transparent;
		border: 0;
		border-bottom: 1px solid var(--line);
		color: var(--text);
	}
	button:disabled {
		opacity: 1;
		color: var(--muted);
	}
	button:disabled .name small {
		white-space: normal;
	}
	.index,
	.length,
	small {
		color: var(--muted);
		font-size: 0.86rem;
	}
	.index {
		min-width: 1.6rem;
		text-align: center;
	}
	.name {
		flex: 1;
		min-width: 0;
	}
	.name > * {
		display: block;
		overflow: hidden;
		text-overflow: ellipsis;
		white-space: nowrap;
	}
	.name .availability {
		display: flex;
		gap: 0.3rem;
		align-items: center;
		color: var(--muted);
		font-size: 0.76rem;
		line-height: 1.35;
	}
	.length {
		font-variant-numeric: tabular-nums;
	}
	.rating {
		flex: none;
		display: inline-flex;
		align-items: center;
		gap: 0.125rem;
		color: var(--text);
	}
	.album-row {
		display: grid;
		grid-template-columns: 1.2rem minmax(0, 1fr);
		align-items: start;
		min-height: 54px;
		padding: 0.52rem 0;
		border: 0;
		column-gap: 0.5rem;
	}
	.album-row.with-flames {
		grid-template-columns: 16px 1.2rem minmax(0, 1fr);
	}
	.album-row :global(.flame-slot),
	.album-row .index {
		display: grid;
		place-items: center;
		min-width: 0;
		block-size: 1.4rem;
	}
	.album-row :is(.length, .index, small) {
		color: var(--album-secondary, var(--muted));
	}
	.album-row .name {
		overflow: hidden;
		position: relative;
	}
	.album-row .name strong {
		font-weight: 560;
		line-height: 1.4rem;
	}
	.track-meta small {
		display: block;
		min-width: 0;
		overflow: hidden;
		text-overflow: ellipsis;
	}
	.album-row .track-meta {
		display: flex;
		align-items: center;
		gap: 0.45rem;
		margin-top: 0.15rem;
	}
	.album-row .track-meta small {
		flex: 0 1 auto;
	}
	.album-row .availability:not(.offline) {
		position: absolute;
		width: 1px;
		height: 1px;
		overflow: hidden;
		clip-path: inset(50%);
	}
</style>
