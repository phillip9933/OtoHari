<script lang="ts">
	import { tr } from '../i18n';
	import DetailText from './DetailText.svelte';
	let {
		name,
		identity,
		biography,
		summary
	}: { name: string; identity: string; biography: string; summary?: string } = $props();
</script>

<div class="overview">
	{#if identity}<p class="identity">{identity}</p>{/if}
	{#if biography}
		<DetailText
			title={tr('Artist biography', 'アーティストの略歴')}
			label={tr('Read artist biography', 'アーティストの略歴を読む')}
			context={name}
			text={biography}
		/>
	{:else if summary}
		<p class="identity">{summary}</p>
	{/if}
</div>

<style>
	.overview {
		min-width: 0;
		color: var(--muted);
		overflow-wrap: anywhere;
	}
	.identity {
		margin: 0 0 0.3rem;
		font-size: 0.84rem;
	}
</style>
