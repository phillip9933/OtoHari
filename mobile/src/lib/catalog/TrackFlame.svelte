<script lang="ts">
	import { Flame } from '@lucide/svelte';
	import { uiText } from '../i18n';
	import { TIER_LABELS, type TrackPopularityTier } from './trackPopularity';
	let { tier, id }: { tier?: TrackPopularityTier; id?: string } = $props();
</script>

<span class="flame-slot"
	>{#if tier}<span
			{id}
			role="img"
			aria-label={uiText(TIER_LABELS[tier])}
			title={uiText(TIER_LABELS[tier])}
			data-popularity={tier}
		>
			<Flame
				size={15}
				fill={tier === 'widely_played' ? 'currentColor' : 'none'}
				aria-hidden="true"
			/>
		</span>{/if}</span
>

<style>
	.flame-slot {
		display: inline-flex;
		flex: 0 0 16px;
		width: 16px;
		justify-content: center;
		vertical-align: middle;
	}
	[data-popularity] {
		display: inline-flex;
		color: var(--album-secondary, var(--muted));
	}
	[data-popularity='widely_played'] {
		color: var(--text);
	}
</style>
