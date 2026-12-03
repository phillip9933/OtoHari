<script lang="ts">
	import { Play } from '@lucide/svelte';
	import { uiText } from '../i18n';

	let {
		title,
		preview,
		offline,
		onopen
	}: {
		title: string;
		preview: boolean;
		offline: boolean;
		onopen: (trigger: HTMLButtonElement) => void;
	} = $props();

	const action = $derived(
		offline
			? uiText('Connect to DroppedNeedle to view your listening history.')
			: uiText('Play your recap')
	);
</script>

<h2 class:compact={!preview}>
	<button disabled={offline} onclick={(event) => onopen(event.currentTarget)}>
		<span class="copy">
			<span class="title">{title}</span>
			<span class="action">
				{#if !offline}<Play size={14} fill="currentColor" aria-hidden="true" />{/if}
				{action}
			</span>
		</span>
		{#if preview}
			<span class="sleeve" aria-hidden="true"><span class="record"></span></span>
		{/if}
	</button>
</h2>

<style>
	h2 {
		margin: 0;
	}
	button {
		position: relative;
		isolation: isolate;
		display: flex;
		width: 100%;
		align-items: center;
		min-height: 8.5rem;
		padding: 1.3rem clamp(1rem, 5vw, 2rem);
		overflow: hidden;
		color: #fff1d3;
		background: #292142;
		border: 0;
		border-radius: var(--radius);
		text-align: start;
	}
	button:focus-visible {
		outline: 3px solid var(--accent);
		outline-offset: 2px;
	}
	.copy {
		z-index: 1;
		display: grid;
		gap: 0.6rem;
		max-width: 68%;
	}
	.title {
		font-size: clamp(1.8rem, 6vw, 2.5rem);
		font-weight: 750;
		line-height: 1.05;
		letter-spacing: -0.04em;
		overflow-wrap: anywhere;
	}
	.action {
		display: flex;
		align-items: center;
		gap: 0.4rem;
		font-size: 0.88rem;
		font-weight: 600;
		line-height: 1.35;
	}
	.action :global(svg) {
		flex-shrink: 0;
	}
	.sleeve {
		position: absolute;
		inset: 0 0 0 auto;
		display: grid;
		width: 31%;
		place-items: center;
		overflow: hidden;
		background: #f79275;
	}
	.record {
		position: absolute;
		inset-inline-start: 5%;
		width: max(8.5rem, 135%);
		aspect-ratio: 1;
		border-radius: 50%;
		background:
			radial-gradient(circle, #292142 0 2%, #edfb9c 2.5% 20%, #292142 20.5% 27%, transparent 27.5%),
			repeating-radial-gradient(circle, #292142 0 4.5%, #b4a3d5 5% 6%, #292142 6.5% 9%);
	}
	.compact button {
		justify-content: space-between;
		min-height: 3.5rem;
		padding: 0.55rem 0;
		color: var(--text);
		background: transparent;
		border-radius: 0;
	}
	.compact .copy {
		width: 100%;
		max-width: none;
		grid-template-columns: minmax(0, 1fr) auto;
		align-items: center;
	}
	.compact .title {
		font-size: 1.08rem;
		letter-spacing: normal;
	}
	.compact .action {
		color: var(--muted);
		max-width: 12em;
	}
	@media (max-width: 24rem) {
		.compact .copy {
			grid-template-columns: 1fr;
			gap: 0.25rem;
		}
		.compact .action {
			max-width: none;
		}
	}
</style>
