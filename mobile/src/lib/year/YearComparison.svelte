<script lang="ts">
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { uiText, uiFormat } from '../i18n';
	import type { YearReview, yearReviewReader } from './review';
	import type { YearSummary } from './yearIndex';
	import { calendarDay, compareTotals, compareMonths, matchedMonths } from './comparison';

	let {
		readReview,
		years,
		initialYear
	}: {
		readReview: ReturnType<typeof yearReviewReader>;
		years: YearSummary[];
		initialYear: number;
	} = $props();
	const available = $derived(years.map((item) => item.year));
	let selectedFirst = $state<number>();
	let selectedSecond = $state<number>();
	const first = $derived(
		selectedFirst !== undefined && available.includes(selectedFirst)
			? selectedFirst
			: available.includes(initialYear)
				? initialYear
				: available[0]
	);
	const second = $derived.by(() => {
		if (
			selectedSecond !== undefined &&
			selectedSecond !== first &&
			available.includes(selectedSecond)
		)
			return selectedSecond;
		const others = years.filter((item) => item.year !== first);
		const full = others.filter((item) => item.state !== 'too_few_plays');
		const choices = full.length ? full : others;
		return (choices.find((item) => item.year < first) ?? choices.at(-1))?.year;
	});
	let reviews = $state.raw<[YearReview, YearReview] | undefined>();
	let failed = $state(false);
	let showMonths = $state(false);
	let attempt = $state(0);
	const locale = document.documentElement.lang || navigator.language;
	const number = new Intl.NumberFormat(locale);
	const signed = new Intl.NumberFormat(locale, { signDisplay: 'exceptZero' });
	const date = new Intl.DateTimeFormat(locale, { month: 'short', day: 'numeric', timeZone: 'UTC' });
	const heading = $props.id();
	const sides = ['first', 'second'] as const;
	const monthFormat = new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC' });
	const months = $derived(reviews ? compareMonths(...reviews) : []);
	const matched = $derived(matchedMonths(months));
	const monthlyMax = $derived(
		Math.max(1, ...months.flatMap((row) => row.values.map((point) => point.plays ?? 0)))
	);

	function selectYear(side: 'first' | 'second', value: number) {
		if (!available.includes(value)) return;
		if (side === 'first') {
			selectedSecond = value === second ? first : second;
			selectedFirst = value;
		} else {
			selectedFirst = value === first ? second : first;
			selectedSecond = value;
		}
	}

	$effect(() => {
		const read = readReview,
			a = first,
			b = second;
		void attempt;
		reviews = undefined;
		failed = false;
		if (!a || !b) return;
		const request = new AbortController();
		void Promise.all([read(a, request.signal), read(b, request.signal)]).then(
			(pair) => {
				if (!request.signal.aborted) reviews = pair;
			},
			() => {
				if (!request.signal.aborted) failed = true;
			}
		);
		return () => request.abort();
	});

	function period(review: YearReview) {
		const begin = calendarDay(review.first_day, review.year);
		const end = calendarDay(review.last_day, review.year);
		return begin && end && begin <= end ? date.formatRange(begin, end) : '';
	}
</script>

{#snippet value(amount: number | null, difference = false)}
	{#if amount === null}
		<span class="unknown"
			><span aria-hidden="true">—</span><span class="sr">{uiText('Not reported')}</span></span
		>
	{:else}
		{(difference ? signed : number).format(amount)}
	{/if}
{/snippet}

<section class="comparison" aria-labelledby={heading}>
	<h2 id={heading} tabindex="-1">{uiText('Compare years')}</h2>
	{#if first && second}
		<div class="pickers">
			{#each sides as side, i (side)}
				{@const label = uiText(side === 'first' ? 'First year' : 'Second year')}
				{@const selected = side === 'first' ? first : second}
				{@const state = reviews?.[i]?.state ?? years.find((item) => item.year === selected)?.state}
				<label class="picker">
					<span>{label}</span>
					<InlineChoice {label} {selected}>
						<select
							value={selected}
							onchange={(event) => selectYear(side, Number(event.currentTarget.value))}
						>
							{#each available as item (item)}<option value={item}>{item}</option>{/each}
						</select>
					</InlineChoice>
					<small
						>{uiText(
							state === 'too_few_plays'
								? 'Play count only'
								: state === 'in_progress'
									? 'Year so far'
									: 'Full year'
						)}</small
					>
					{#if reviews}<small class="period">{period(reviews[i])}</small>{/if}
				</label>
			{/each}
		</div>
		{#if failed}
			<p role="alert">{uiText('Could not load your recap.')}</p>
			<button class="retry" onclick={() => attempt++}>{uiText('Retry')}</button>
		{:else if !reviews}
			<p role="status">{uiText('Loading your year…')}</p>
		{:else}
			<table class="totals">
				<caption>{uiFormat('Change from {second} to {first}', { second, first })}</caption>
				<thead>
					<tr>
						<td aria-hidden="true"></td>
						<th scope="col">{first}</th>
						<th scope="col">{second}</th>
						<th scope="col">{uiText('Difference')}</th>
					</tr>
				</thead>
				<tbody>
					{#each compareTotals(...reviews) as metric (metric.label)}
						<tr>
							<th scope="row">{uiText(metric.label)}</th>
							<td>{@render value(metric.first)}</td>
							<td>{@render value(metric.second)}</td>
							<td>{@render value(metric.difference, true)}</td>
						</tr>
					{/each}
				</tbody>
			</table>
			{#if reviews.some((item) => item.state === 'too_few_plays')}
				<p class="hint">
					{uiText('Only play counts can be compared when a year has limited listening history.')}
				</p>
			{:else if reviews.some((item) => item.plays_without_length > 0)}
				<p class="hint">{uiText('Minutes exclude plays with unknown track lengths.')}</p>
			{/if}
			{#if months.length}
				<details class="monthly" bind:open={showMonths}>
					<summary>{uiText('Plays by month')}</summary>
					<table aria-label={uiText('Plays by month')}>
						<thead>
							<tr>
								<th scope="col">{uiText('Month')}</th>
								<th scope="col">{first}</th>
								<th scope="col">{second}</th>
							</tr>
						</thead>
						<tbody>
							{#if matched}
								<tr class="matched">
									<th scope="row"
										>{uiFormat('Completed months through {month}', {
											month: monthFormat.format(Date.UTC(first, matched.month, 15))
										})}</th
									>
									{#each matched.totals as total, side (side)}<td>{number.format(total)}</td>{/each}
								</tr>
							{/if}
							{#each months as row (row.month)}
								<tr>
									<th scope="row">{monthFormat.format(Date.UTC(first, row.month, 15))}</th>
									{#each row.values as point, side (side)}
										<td>
											{#if point.plays === null}
												<span aria-hidden="true">—</span>
												<span class="sr">{uiText('Not yet available')}</span>
											{:else}
												{number.format(point.plays)}
												<i
													class="bar"
													aria-hidden="true"
													style:width={(100 * point.plays) / monthlyMax + '%'}
												></i>
												{#if point.through}
													<small
														>{uiFormat('Through {date}', {
															date: date.format(point.through)
														})}</small
													>
												{/if}
											{/if}
										</td>
									{/each}
								</tr>
							{/each}
						</tbody>
					</table>
				</details>
			{/if}
			{#if reviews.every((item) => item.state !== 'too_few_plays') && reviews.some((item) => item.top_songs.length || item.top_artists.length)}
				<div class="favorites">
					{#each reviews as review (review.year)}
						<article>
							<h3>{review.year}</h3>
							<dl>
								<dt>{uiText('Top song')}</dt>
								<dd>
									{review.top_songs[0]?.name || uiText('Not reported')}
									{#if review.top_songs[0]?.artist_name}
										<small>{review.top_songs[0].artist_name}</small>
									{/if}
								</dd>
								<dt>{uiText('Top artist')}</dt>
								<dd>{review.top_artists[0]?.name || uiText('Not reported')}</dd>
							</dl>
						</article>
					{/each}
				</div>
			{/if}
		{/if}
	{:else}
		<p>{uiText('Two years of listening history are needed to compare.')}</p>
	{/if}
</section>

<style>
	.comparison {
		box-sizing: border-box;
		width: 100%;
		min-height: 0;
		flex: 1;
		padding: 0.5rem clamp(0.8rem, 4vw, 2rem) 1.5rem;
		overflow: auto;
		overscroll-behavior: contain;
		color: #fff5ea;
		background: #201a29;
		font-variant-numeric: tabular-nums;
	}
	h2 {
		margin: 0 0 0.85rem;
		font-size: clamp(1.5rem, 6vw, 2.25rem);
		line-height: 1.05;
	}
	.pickers,
	.favorites {
		display: grid;
		grid-template-columns: repeat(2, minmax(0, 1fr));
		gap: 0.65rem;
	}
	.picker {
		display: grid;
		min-width: 0;
		margin: 0;
		align-content: start;
		gap: 0.3rem;
		border-top: 3px solid #edaa8a;
		padding-top: 0.45rem;
	}
	.picker:nth-child(2) {
		border-color: #c2acec;
	}
	.picker > span:first-child,
	.hint,
	.picker small,
	dt {
		color: #d3c5d9;
		font-size: 0.8rem;
	}
	.picker :global(select) {
		padding-inline-start: 0.6rem;
		font-size: 1.15rem;
		font-weight: 700;
		border: 1px solid #62516a;
		border-radius: 0.5rem;
		color: #fff5ea;
		background: #34293e;
	}
	.picker small {
		margin: 0;
		line-height: 1.2;
	}
	.picker .period {
		color: #fff5ea;
	}
	.totals {
		width: 100%;
		table-layout: fixed;
		margin-top: 1.1rem;
		border-collapse: collapse;
		font-size: 0.92rem;
	}
	caption {
		text-align: start;
		font-size: 1.1rem;
		font-weight: 650;
		margin-bottom: 0.45rem;
	}
	th,
	td {
		padding: 0.58rem 0.18rem;
		text-align: end;
		overflow-wrap: anywhere;
		border-bottom: 1px solid #473a4e;
	}
	thead td {
		width: 36%;
	}
	thead th {
		font-size: 0.78rem;
		font-weight: 600;
		color: #d3c5d9;
	}
	thead th:nth-child(2) {
		color: #edaa8a;
	}
	thead th:nth-child(3) {
		color: #cdb9f2;
	}
	tbody th {
		text-align: start;
		font-size: 0.86rem;
		line-height: 1.25;
		font-weight: 530;
	}
	tbody td:last-child {
		font-weight: 700;
	}
	.hint {
		margin: 0.55rem 0 0;
	}
	.monthly {
		margin-top: 0.8rem;
	}
	.monthly summary {
		display: list-item;
		min-height: 44px;
		align-content: center;
		padding: 0.55rem 0.75rem;
		background: #392e43;
		color: #fff5ea;
		border-radius: 0.5rem;
		cursor: pointer;
		font-weight: 600;
	}
	.monthly table {
		width: 100%;
		table-layout: fixed;
		border-collapse: collapse;
		font-size: 0.88rem;
	}
	.matched {
		background: #34293e;
	}
	.matched td {
		font-weight: 700;
	}
	.monthly th:first-child {
		text-align: start;
	}
	.monthly td {
		vertical-align: top;
	}
	.bar {
		display: block;
		height: 0.24rem;
		margin: 0.2rem 0 0 auto;
		border-radius: 1rem;
		background: #edaa8a;
	}
	.monthly td:nth-child(3) .bar {
		background: #cdb9f2;
	}
	.monthly small {
		display: block;
		color: #d3c5d9;
		font-weight: 400;
	}
	.unknown {
		color: #c9becd;
	}
	.favorites {
		margin-top: 1rem;
	}
	article {
		min-width: 0;
		border-radius: 0.6rem;
		padding: 0.65rem;
		background: #302636;
		overflow-wrap: anywhere;
	}
	h3 {
		color: #edaa8a;
		font-size: 1.03rem;
		margin: 0 0 0.65rem;
	}
	article:nth-child(2) h3 {
		color: #cdb9f2;
	}
	dl,
	dd {
		margin: 0;
	}
	dd {
		font-weight: 650;
		line-height: 1.25;
		margin-top: 0.15rem;
	}
	dd small {
		display: block;
		margin-top: 0.18rem;
		color: #d3c5d9;
		font-weight: 450;
	}
	dt:not(:first-child) {
		margin-top: 0.7rem;
	}
	.retry {
		min-height: 44px;
		padding-inline: 1rem;
		border: 0;
		border-radius: 0.5rem;
		color: #33233d;
		background: #e2ef95;
	}
	.sr {
		position: absolute;
		width: 1px;
		height: 1px;
		overflow: hidden;
		clip-path: inset(50%);
		white-space: nowrap;
	}
</style>
