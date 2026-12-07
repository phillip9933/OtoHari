<script lang="ts">
	import { ChartColumn, ChevronRight } from '@lucide/svelte';
	import type { Snippet } from 'svelte';
	import { uiFormat, uiText } from '../i18n';
	import type { YearSummary } from './yearIndex';

	let {
		years,
		locale,
		onselect,
		oncompare,
		children
	}: {
		years: YearSummary[];
		locale: string;
		onselect: (year: number) => void;
		oncompare: () => void;
		children: Snippet;
	} = $props();
	const number = $derived(new Intl.NumberFormat(locale));
	const archiveId = $props.id();
</script>

<section class="archive" aria-labelledby={archiveId}>
	<header>
		<h2 id={archiveId} tabindex="-1">{uiText('Recap history')}</h2>
		{#if years.length >= 2}
			<button class="compare" data-open-compare onclick={oncompare}
				><ChartColumn size={17} aria-hidden="true" />{uiText('Compare years')}</button
			>
		{/if}
	</header>
	{#if years.length}
		<ul>
			{#each years as item (item.year)}
				{@const rowId = archiveId + '-' + item.year}
				<li>
					<button
						class="entry"
						data-history-year={item.year}
						aria-describedby={rowId + '-state ' + rowId + '-plays'}
						aria-label={uiFormat('View {year} recap', { year: item.year })}
						onclick={() => onselect(item.year)}
					>
						<span class="stamp" aria-hidden="true"><i></i></span>
						<span class="copy"
							><strong>{item.year}</strong>
							<span id={rowId + '-state'}
								>{item.state === 'in_progress'
									? uiText('Year so far')
									: item.state === 'too_few_plays'
										? uiText('Play count only')
										: uiText('Full year')}</span
							>
						</span>
						<span class="plays" id={rowId + '-plays'}
							>{item.plays === 1
								? uiText('1 play')
								: uiFormat('{count} plays', { count: number.format(item.plays) })}</span
						>
						<ChevronRight size={17} aria-hidden="true" />
					</button>
				</li>
			{/each}
		</ul>
	{:else}
		<div class="empty">{@render children()}</div>
	{/if}
</section>

<style>
	.archive {
		box-sizing: border-box;
		width: 100%;
		min-height: 0;
		max-width: 46rem;
		margin: 0 auto;
		padding: clamp(0.9rem, 4vw, 2rem);
		overflow-y: auto;
		overscroll-behavior: contain;
	}
	header,
	.entry,
	.compare {
		display: flex;
		align-items: center;
	}
	header {
		flex-wrap: wrap;
		gap: 0.75rem;
		justify-content: space-between;
		margin-bottom: 1.2rem;
	}
	h2 {
		margin: 0;
		font-size: clamp(1.55rem, 6vw, 2.15rem);
		line-height: 1.15;
	}
	button {
		color: inherit;
		font: inherit;
		cursor: pointer;
		border: 0;
		box-shadow: none;
	}
	button:focus-visible {
		outline: 2px solid #e2ef95;
		outline-offset: -3px;
	}
	.compare {
		gap: 0.4rem;
		min-height: 44px;
		padding: 0.5rem 0.85rem;
		border-radius: 0.7rem;
		background: #e2ef95;
		color: #302235;
		font-weight: 650;
	}
	ul {
		list-style: none;
		padding: 0;
		margin: 0;
	}
	li {
		border-top: 1px solid #514354;
	}
	.entry {
		width: 100%;
		gap: clamp(0.55rem, 3vw, 1rem);
		min-height: 4.4rem;
		text-align: start;
		background: transparent;
		padding: 0.6rem 0.15rem;
	}
	.entry:active {
		background: #372c40;
	}
	.entry :global(svg) {
		flex-shrink: 0;
		color: #d3c4d6;
	}
	.stamp {
		flex: none;
		position: relative;
		width: 2.6rem;
		aspect-ratio: 1;
		overflow: hidden;
		border-radius: 0.36rem;
		background: #f79275;
	}
	.stamp i {
		position: absolute;
		inset: 8% -16% -18% 4%;
		border-radius: 50%;
		background:
			radial-gradient(circle, #34263b 0 3%, #edfb9c 4% 19%, transparent 20%),
			repeating-radial-gradient(circle, #34263b 0 7%, #b6a3c8 8% 10%, #34263b 11% 15%);
	}
	li:nth-child(3n + 2) .stamp {
		background: #bcafd8;
	}
	li:nth-child(3n) .stamp {
		background: #daed8a;
	}
	.copy {
		display: grid;
		gap: 0.17rem;
	}
	.copy strong {
		font-size: 1.2rem;
		font-variant-numeric: tabular-nums;
	}
	.copy span,
	.plays {
		color: #d9cadb;
		font-size: 0.86rem;
	}
	.plays {
		margin-inline-start: auto;
		text-align: end;
	}
	.empty {
		padding-block: 1rem;
	}
</style>
