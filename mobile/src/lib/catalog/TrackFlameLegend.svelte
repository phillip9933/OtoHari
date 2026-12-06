<script lang="ts">
	import { uiText } from '../i18n';
	import TrackFlame from './TrackFlame.svelte';
	import { TIER_LABELS, type TrackPopularityFlames } from './trackPopularity';
	let { mode }: { mode?: TrackPopularityFlames } = $props();
</script>

<p class="legend">
	{#if mode === 'all'}<span
			><i aria-hidden="true"><TrackFlame tier="widely_played" /></i>{uiText(
				TIER_LABELS.widely_played
			)}</span
		>{/if}
	<span
		><i aria-hidden="true"><TrackFlame tier="album_standout" /></i>{uiText(
			TIER_LABELS.album_standout
		)}</span
	>
</p>

<style>
	.legend,
	.legend span {
		display: flex;
		align-items: center;
	}
	.legend {
		flex-wrap: wrap;
		gap: 0.25rem 1rem;
		color: var(--album-secondary, var(--muted));
		font-size: 0.8rem;
	}
	.legend span {
		gap: 0.25rem;
	}
</style>
