<script lang="ts">
	import CatalogSample from './CatalogSample.svelte';
	import { uiText } from '../i18n';
	import type { Session } from '../connection';
	import { errorMessage, type Album, type OnPlay } from './catalog';
	import { artistChart, type DiscoverArtistRef } from './discovery';
	import Albums from './Albums.svelte';
	import { trackChoice } from './librarySelection.svelte';
	import TrackRow from './TrackRow.svelte';
	let {
		session,
		artist,
		view,
		onviewall,
		onplay,
		active = true,
		onopen
	}: {
		session: Session;
		artist: DiscoverArtistRef;
		active?: boolean;
		view: 'albums' | 'songs';
		onviewall?: () => void;
		onplay: OnPlay;
		onopen: (a: Album) => void;
	} = $props();
	let retry = $state(0),
		result = $state<Awaited<ReturnType<typeof artistChart>> | null>(null),
		error = $state('');
	$effect(() => {
		const account = session,
			target = artist,
			kind = view;
		const count = onviewall ? 3 : 20;
		const request = new AbortController();
		void retry;
		result = null;
		error = '';
		void artistChart(account, target, kind, request.signal, count).then(
			(data) => {
				if (!request.signal.aborted) result = data;
			},
			(cause) => {
				if (!request.signal.aborted) error = errorMessage(cause);
			}
		);
		return () => request.abort();
	});
</script>

{#if onviewall}
	{#if result?.list?.albums.length}
		<section class="chart-preview" aria-label={uiText('Top albums')}>
			<header>
				<h2>{uiText('Top albums')}</h2>
				<button type="button" class="text-button" onclick={onviewall}>{uiText('See all')}</button>
			</header>
			<Albums {active} {session} albums={result.list.albums.slice(0, 3)} {onopen} strip />
		</section>
	{/if}
{:else}<section data-part="artist-chart">
	{#if error}<p role="alert">{error}</p>
		<button class="secondary" onclick={() => retry++}>{uiText('Try again')}</button
		>{:else if !result}<p role="status">
			{uiText('Loading chart…')}
		</p>
	{:else if result.list && (result.list.albums.length || result.list.unlinked.length)}<Albums
			{active}
			{session}
			albums={result.list.albums}
			{onopen}
		/>{#each result.list.unlinked as label, i (`${i}/${label}`)}<p>{label}</p>{/each}
	{:else if result.songs?.length}{@const tracks =
			result.queue}{#each result.songs as entry, i (entry)}{@const index = entry.index}<TrackRow
				choice={index != null && tracks?.[index]
					? trackChoice(tracks[index], 'chart:' + i)
					: undefined}
				title={entry.song.title}
				artist={entry.song.artist_name}
				position={i + 1}
				onplay={index != null && tracks ? () => onplay(tracks, index) : undefined}
			/>{#if index == null && entry.song.artist_name}<CatalogSample {session} {active} compact song={{title:entry.song.title, artist:entry.song.artist_name}} />{/if}{/each}
	{:else}<p>{result.notice || `No top ${view} found for this artist.`}</p>{/if}
</section>{/if}

<style>
	.chart-preview {
		min-width: 0;
		margin-block-end: 0.9rem;
	}
	.chart-preview header {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 0.5rem;
	}
	.chart-preview h2 {
		margin: 0;
		font-size: 1.12rem;
	}
	.chart-preview button {
		min-height: 44px;
	}
</style>
