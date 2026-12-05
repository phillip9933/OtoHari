<script lang="ts">
	import { uiText } from '../i18n';
	let { labels, singleLine = false }: { labels: string[]; singleLine?: boolean } = $props();
</script>

{#if labels.length}
	<ul class="applied" class:single-line={singleLine} aria-label={uiText('Filters applied')}>
		{#each labels as label, i (i)}<li>{label}</li>{/each}
	</ul>
{/if}

<style>
	.applied {
		display: flex;
		flex-wrap: wrap;
		gap: 0.35rem;
		margin: 0.45rem 0;
		padding: 0;
		list-style: none;
	}
	.single-line {
		flex-wrap: nowrap;
		overflow-x: auto;
		min-width: 0;
		margin-block: 0;
	}
	.single-line li {
		flex: none;
		white-space: nowrap;
		max-width: none;
	}
	li {
		max-width: 100%;
		overflow-wrap: anywhere;
		padding: 0.15rem 0.6rem;
		border-radius: 1rem;
		font-size: 0.82rem;
		font-weight: 600;
		color: var(--text);
		background: var(--raised);
		border: 1px solid var(--line);
	}
</style>
