<script lang="ts">
	import type { Snippet } from 'svelte';
	import type { Session } from '../connection';
	import { uiText, uiFormat } from '../i18n';
	import Cover from '../catalog/Cover.svelte';
	import { chapterTitle, chapterTitles, type Chapter } from './chapters';
	import { reviewCover, type RecapInsights, type YearReview } from './review';

	let {
		playing,
		inactive,
		chapter,
		review,
		insights,
		session,
		locale,
		actions
	}: {
		playing: boolean;
		inactive: boolean;
		chapter: Chapter;
		review: YearReview;
		insights: RecapInsights;
		session: Session;
		locale: string;
		actions: Snippet;
	} = $props();
	const number = $derived(new Intl.NumberFormat(locale));
	const monthFormat = $derived(new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC' }));
	const shortDate = $derived(
		new Intl.DateTimeFormat(locale, { month: 'short', day: 'numeric', timeZone: 'UTC' })
	);
	const maxMonth = $derived(Math.max(1, ...review.months));
	const artistTimes = $derived(
		new Map(insights.artistMinutes.map((row) => [row.name, row.minutes]))
	);
	function dateLabel(day: string) {
		const date = new Date(day + 'T12:00:00Z');
		return Number.isNaN(date.getTime()) ? '' : shortDate.format(date);
	}
	const countLabel = (value: number) =>
		value === 1 ? uiText('1 play') : uiFormat('{count} plays', { count: number.format(value) });
</script>

<section inert={inactive} class="chapter {chapter}" aria-label={uiText(chapterTitle(chapter, review))}>
	<div class="face">
		{#if chapter === 'minutes'}
			<div class="pressing" class:spinning={playing} aria-hidden="true"><i></i></div>
			<div class="stat">
				<h2>{uiText(chapterTitles.minutes)}</h2>
				<strong class="figure">{number.format(Math.round(review.listened_ms / 60000))}</strong>
				<p>{uiText('Estimated from the lengths of the songs you played.')}</p>
			</div>
		{:else if chapter === 'streak' && review.longest_streak}
			<div class="stubs" aria-hidden="true"><i></i><i></i><i></i></div>
			<div class="ticket">
				<h2>{uiText(chapterTitles.streak)}</h2>
				<strong class="figure">{number.format(review.longest_streak.days)}</strong>
				<span class="unit">{uiText('Days in a row')}</span>
				{#if review.longest_streak.first_day && review.longest_streak.last_day}
					<p>
						{dateLabel(review.longest_streak.first_day)} – {dateLabel(
							review.longest_streak.last_day
						)}
					</p>
				{/if}
			</div>
		{:else if chapter === 'plays'}
			<div class="meters" aria-hidden="true">
				{#each [32, 48, 37, 62, 53, 75, 69, 89, 83, 100] as height (height)}<i
						style:--level={height + '%'}
					></i>{/each}
			</div>
			<div class="stat">
				<h2>{uiText(chapterTitles.plays)}</h2>
				<strong class="figure">{number.format(review.plays)}</strong>
				{#if review.songs !== undefined}<p>{uiFormat('{count} distinct songs', { count: number.format(review.songs) })}</p>{/if}
				<p>
					{uiFormat('{days} listening days · {artists} artists', {
						days: number.format(review.days_played),
						artists: number.format(review.artists)
					})}
				</p>
			</div>
		{:else if chapter === 'songs'}
			<h2>{uiText(chapterTitles.songs)}</h2>
			<ol class="charts">
				{#each review.top_songs.slice(0, 5) as song, i (i)}
					<li>
						<b>{String(i + 1).padStart(2, '0')}</b>
						<Cover {session} path={reviewCover(song)} seed={song.name} />
						<div class="name"><strong>{song.name}</strong><span>{song.artist_name}</span></div>
						<small>{countLabel(song.plays)}</small>
					</li>
				{/each}
			</ol>
		{:else if chapter === 'artists'}
			<h2>{uiText(chapterTitles.artists)}</h2>
			<ol class="lineup">
				{#each review.top_artists.slice(0, 5) as artist, i (i)}
					{@const minutes = typeof artist.listened_ms === 'number' && Number.isSafeInteger(artist.listened_ms) && artist.listened_ms >= 0
						? Math.round(artist.listened_ms / 60000) : artistTimes.get(artist.name)}
					<li>
						<b>{String(i + 1).padStart(2, '0')}</b>
						<div>
							<strong>{artist.name}</strong>
							<small
								>{countLabel(artist.plays)}{#if minutes !== undefined}
									· {uiFormat('{minutes} min', {
										minutes: number.format(minutes)
									})}{/if}</small
							>
						</div>
					</li>
				{/each}
			</ol>
			{#if artistTimes.size}<p>{uiText('Minutes are estimates from your ranked songs.')}</p>{/if}
		{:else if chapter === 'genres'}
			<h2>{uiText(chapterTitle(chapter, review))}</h2>
			<ol class="genre-list">
				{#each insights.genres.slice(0, 5) as genre (genre.name)}
					<li>
						<div><strong>{genre.name}</strong><small>{countLabel(genre.plays)}</small></div>
						<span
							aria-hidden="true"
							style:--level={(100 * genre.plays) / Math.max(1, insights.genres[0].plays) + '%'}
						></span>
					</li>
				{/each}
			</ol>
		{:else if chapter === 'album'}
			{@const album = review.top_albums[0]}
			<h2>{uiText(chapterTitles.album)}</h2>
			<div class="sleeved">
				<i aria-hidden="true"></i><Cover {session} path={reviewCover(album)} seed={album.name} />
			</div>
			<div>
				<strong class="release">{album.name}</strong>
				<p>{album.artist_name} · {countLabel(album.plays)}</p>
			</div>
		{:else if chapter === 'months'}
			<h2>{uiText(chapterTitles.months)}</h2>
			{#if review.busiest_month}
				<strong class="release"
					>{monthFormat.format(Date.UTC(review.year, review.busiest_month.month - 1, 15))}</strong
				>
				<p>
					{review.busiest_month.plays === 1
						? uiText('Your busiest month · 1 play')
						: uiFormat('Your busiest month · {count} plays', {
								count: number.format(review.busiest_month.plays)
							})}
				</p>
			{/if}
			{#if review.busiest_month && review.month_artists?.[review.busiest_month.month - 1]}
				<p>{uiText('Top artist')} · {review.month_artists[review.busiest_month.month - 1]?.name}</p>
			{/if}
			<div class="months-chart" role="list" aria-label={uiText('Plays by month')}>
				{#each review.months as plays, i (i)}
					<div
						role="listitem"
						aria-label={monthFormat.format(Date.UTC(review.year, i, 15)) +
							' · ' +
							countLabel(plays)}
					>
						<i
							aria-hidden="true"
							style:--level={(100 * plays) / maxMonth + '%'}
							class:peak={plays > 0 && plays === maxMonth}
						></i>
						<small aria-hidden="true">{String(i + 1).padStart(2, '0')}</small>
					</div>
				{/each}
			</div>
		{:else if chapter === 'encore'}
			<div class="record-stack" aria-hidden="true"><i></i><i></i><i></i></div>
			<h2>{uiText(chapterTitles.encore)}</h2>
			{@render actions()}
		{/if}
	</div>
</section>

<style>
	.chapter {
		height: 100%;
		width: 100%;
		overflow: auto;
		overscroll-behavior-y: contain;
		scrollbar-width: thin;
		color: var(--ink);
		background: var(--paper);
		container-type: inline-size;
	}
	.face {
		box-sizing: border-box;
		min-height: 100%;
		padding: clamp(1.25rem, 6cqw, 2.4rem);
		display: flex;
		flex-direction: column;
		justify-content: center;
		gap: clamp(0.85rem, 2.8cqw, 1.6rem);
		max-width: 54rem;
		margin: auto;
		position: relative;
		isolation: isolate;
		overflow: hidden;
	}
	.chapter .face :is(h2, p, ol) {
		margin: 0;
		color: inherit;
	}
	.chapter .face h2 {
		font: inherit;
		font-weight: 850;
		font-size: clamp(1.8rem, 9cqw, 4rem);
		line-height: 1;
		letter-spacing: -0.055em;
		text-wrap: balance;
	}
	.chapter .face p {
		color: var(--ink);
		font-size: clamp(0.87rem, 3.4cqw, 1.15rem);
		line-height: 1.4;
	}
	.stat {
		position: relative;
		z-index: 1;
	}
	.chapter .stat h2,
	.chapter .ticket h2 {
		font-size: clamp(1.4rem, 6cqw, 2.3rem);
	}
	.figure {
		display: block;
		font-size: clamp(2.5rem, 17.8cqw, 9rem);
		letter-spacing: -0.092em;
		line-height: 1.08;
		font-variant-numeric: tabular-nums;
		overflow-wrap: anywhere;
	}
	.stat p,
	.ticket p {
		margin-top: 0.65rem;
	}
	.minutes {
		--ink: #281843;
		--paper: #e5fb83;
	}
	.pressing,
	.sleeved i,
	.record-stack i {
		background:
			repeating-radial-gradient(circle, transparent 0 3px, #f2d6ff33 4px, transparent 5px 7px),
			conic-gradient(
				from 208deg,
				#342142,
				#532e70 16%,
				#23172e 38%,
				#69467c 54%,
				#21172c 69%,
				#3c254d
			);
		border-radius: 50%;
	}
	.pressing {
		width: min(87cqw, 40dvh, 28rem);
		aspect-ratio: 1;
		margin: 0 -8% 0 auto;
		position: relative;
		box-shadow: -0.32rem 0.49rem 0 #9eb346;
		display: grid;
		place-items: center;
	}
	.pressing i,
	.sleeved i::after,
	.record-stack i::after {
		content: '';
		width: 36%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: radial-gradient(
			circle,
			#301e41 0 4%,
			#ffa17e 4.5% 21%,
			#fc795f 22% 49%,
			#ffb698 50% 51%,
			#fc795f 52%
		);
	}
	.streak {
		--ink: #2a1940;
		--paper: #b0a4ee;
	}
	.ticket {
		position: relative;
		padding: clamp(1.2rem, 7cqw, 3rem);
		border-radius: 1rem;
		background: #ffce93;
		box-shadow: 7px 9px 0 #432a48;
		transform: rotate(-2deg);
	}
	.ticket::after {
		content: '';
		display: block;
		height: 1.5rem;
		margin-top: 1.6rem;
		border-top: 2px dashed #704853;
		background: repeating-linear-gradient(
			90deg,
			#392238 0 3px,
			transparent 3px 7px,
			#392238 7px 8px,
			transparent 8px 13px
		);
		background-clip: content-box;
		padding-top: 0.75rem;
	}
	.unit {
		font-size: clamp(1.2rem, 6cqw, 2.3rem);
		font-weight: 700;
	}
	.stubs {
		height: clamp(2rem, 9dvh, 5rem);
		display: flex;
		justify-content: flex-end;
		margin-bottom: -1rem;
		gap: 8px;
	}
	.stubs i {
		width: 14%;
		background: repeating-linear-gradient(0deg, #443455 0 5px, transparent 5px 8px);
		transform: skew(-20deg);
	}
	.plays {
		--ink: #ffd8ce;
		--paper: #39204d;
	}
	.meters {
		height: min(31dvh, 42cqw);
		display: flex;
		gap: 1.4%;
		align-items: end;
		transform: skew(-9deg);
		margin: 0 5% 3% 3%;
	}
	.meters i {
		width: 9%;
		height: var(--level);
		background: repeating-linear-gradient(to top, #f7ae8f 0 10px, transparent 10px 13px);
	}
	.meters i:nth-child(n + 7) {
		background: repeating-linear-gradient(to top, #d4ed79 0 10px, transparent 10px 13px);
	}
	.songs {
		--ink: #24172c;
		--paper: #f9c7b6;
	}
	ol {
		list-style: none;
		padding: 0;
	}
	.charts li,
	.lineup li {
		display: grid;
		grid-template-columns: auto 2.6rem minmax(0, 1fr) auto;
		align-items: center;
		gap: 0.55rem;
		padding: 0.65rem 0;
		border-bottom: 1px solid color-mix(in srgb, currentColor 28%, transparent);
	}
	.charts b,
	.lineup b,
	small {
		font-size: 0.78rem;
		font-variant-numeric: tabular-nums;
	}
	.charts :global(.cover) {
		width: 2.6rem;
		height: 2.6rem;
		aspect-ratio: 1;
		border-radius: 0.28rem;
	}
	.name strong,
	.name span,
	.lineup strong,
	.lineup small {
		display: block;
		overflow-wrap: anywhere;
	}
	.name strong {
		font-size: clamp(0.95rem, 4.2cqw, 1.35rem);
		line-height: 1.14;
	}
	.name span,
	.lineup small {
		font-size: 0.82rem;
		line-height: 1.25;
		margin-top: 0.2rem;
	}
	.charts li:first-child :global(.cover) {
		width: 3.2rem;
		height: 3.2rem;
	}
	.charts li:first-child {
		grid-template-columns: auto 3.2rem minmax(0, 1fr) auto;
	}
	.charts li:first-child .name strong {
		font-size: clamp(1.16rem, 4.9cqw, 1.6rem);
	}
	@media (prefers-reduced-motion: no-preference) {
		.pressing.spinning::before {
			animation: record-turn 18s linear infinite;
		}
	}
	.pressing::before {
		content: '';
		position: absolute;
		inset: 0;
		border-radius: 50%;
		background: inherit;
	}
	.pressing i {
		z-index: 1;
	}
	@keyframes record-turn {
		to {
			transform: rotate(360deg);
		}
	}
	.artists {
		--ink: #efe8fe;
		--paper: #44306f;
	}
	.lineup li {
		grid-template-columns: 1.8rem 1fr;
	}
	.lineup b {
		color: #d3f477;
		align-self: start;
	}
	.lineup strong,
	.release {
		display: block;
		font-size: clamp(1.15rem, 6.1cqw, 2.5rem);
		line-height: 1.06;
		letter-spacing: -0.035em;
		overflow-wrap: anywhere;
	}
	.genres {
		--ink: #242d27;
		--paper: #aedcc6;
	}
	.genre-list li {
		margin: 1.2rem 0;
	}
	.genre-list li > div {
		display: flex;
		justify-content: space-between;
		align-items: baseline;
		gap: 1rem;
	}
	.genre-list strong {
		font-size: clamp(1.1rem, 5.5cqw, 2.1rem);
		overflow-wrap: anywhere;
	}
	.genre-list span {
		margin-top: 0.3rem;
		display: block;
		width: var(--level);
		height: 0.65rem;
		border-radius: 0 1rem 1rem 0;
		background: #3a3959;
	}
	.genre-list li:nth-child(even) span {
		background: #655391;
	}
	.album {
		--ink: #37243a;
		--paper: #e9bedb;
	}
	.sleeved {
		position: relative;
		width: min(63cqw, 32dvh, 18rem);
		margin: 0.7rem auto 0.7rem 4%;
	}
	.sleeved i {
		position: absolute;
		display: grid;
		place-items: center;
		inset: 2% -26% 2% 30%;
	}
	.sleeved :global(.cover) {
		width: 100%;
		height: auto;
		aspect-ratio: 1;
		position: relative;
		border-radius: 0.25rem;
		box-shadow: 0 0.3rem 0.8rem #2d1d3d40;
	}
	.months {
		--ink: #e8ffc5;
		--paper: #263e37;
	}
	.months-chart {
		display: flex;
		height: min(28dvh, 12rem);
		gap: 1.1%;
	}
	.months-chart > div {
		flex: 1;
		position: relative;
		display: flex;
		flex-direction: column;
		justify-content: flex-end;
		align-items: center;
		min-width: 0;
	}
	.months-chart i {
		width: 90%;
		height: var(--level);
		min-height: 2px;
		background: #9abeac;
		border-radius: 0.25rem 0.25rem 0 0;
	}
	.months-chart i.peak {
		background: #e6fb80;
	}
	.months-chart small {
		position: absolute;
		top: 100%;
		padding-top: 0.18rem;
		font-size: 0.68rem;
	}
	.encore {
		--ink: #eaf89c;
		--paper: #302140;
	}
	.record-stack {
		position: relative;
		height: min(18dvh, 8rem);
		width: 65%;
	}
	.record-stack i {
		position: absolute;
		height: 100%;
		aspect-ratio: 1;
		display: grid;
		place-items: center;
		box-shadow: 0 0 0 2px #957699;
	}
	.record-stack i:nth-child(2) {
		left: 18%;
	}
	.record-stack i:nth-child(3) {
		left: 36%;
	}
	@media (min-aspect-ratio: 13/10) and (min-width: 540px) {
		.minutes .face,
		.plays .face,
		.album .face,
		.streak .face {
			display: grid;
			grid-template-columns: 1fr 1fr;
			align-content: center;
			align-items: center;
		}
		.album h2 {
			grid-column: 1/-1;
		}
		.pressing {
			width: min(38cqw, 52dvh);
			margin: 0;
		}
		.stubs {
			height: 55%;
		}
		.charts li,
		.lineup li {
			padding: 0.32rem 0;
		}
	}
</style>
