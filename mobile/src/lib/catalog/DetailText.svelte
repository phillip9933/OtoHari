<script lang="ts">
	import PlayerSheet from '../player/PlayerSheet.svelte';
	let {
		title,
		label = title,
		context,
		text
	}: { title: string; label?: string; context: string; text: string } = $props();
	let expanded = $state(false);
</script>

<button aria-label={label} aria-haspopup="dialog" onclick={() => (expanded = true)}>
	<span class="teaser">{text}</span>
</button>
{#if expanded}
	<PlayerSheet {title} {context} fullScreen onclose={() => (expanded = false)}>
		<p>{text}</p>
	</PlayerSheet>
{/if}

<style>
	button {
		display: block;
		min-height: 44px;
		width: 100%;
		padding: 0;
		text-align: start;
		color: var(--muted);
	}
	button:active {
		color: var(--text);
	}
	button span {
		display: -webkit-box;
		-webkit-box-orient: vertical;
		-webkit-line-clamp: 3;
		line-clamp: 3;
		overflow: hidden;
		overflow-wrap: anywhere;
		line-height: 1.4;
	}
	p {
		max-width: 65ch;
		margin: 0;
		white-space: pre-wrap;
		overflow-wrap: anywhere;
		line-height: 1.65;
	}
</style>
