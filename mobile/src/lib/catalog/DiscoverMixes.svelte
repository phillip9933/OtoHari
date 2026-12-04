<script lang="ts">
	import { tr } from '../i18n';
	import type { Session } from '../connection';
	import type { Preview } from '../boards/display';
	import DiscoverSample from './DiscoverSample.svelte';
	import PreviewItem from '../boards/PreviewItem.svelte';
	import { errorMessage, type Album, type OnPlay } from './catalog';
	import { mixTrack, shelfAlbum, type DailyMix } from './discoverShelves';

	let {
		session,
		mixes,
		active,
		display,
		onplay,
		onopen
	}: {
		session: Session;
		mixes: DailyMix[];
		active: boolean;
		display: Preview;
		onplay: OnPlay;
		onopen: (album: Album) => void;
	} = $props();
	let selected = $state<string | null>(null);
	let pending = $state(false);
	let error = $state('');
	const mix = $derived(mixes.find((row) => row.id === selected));
	const tracks = $derived(mix?.tracks.map(mixTrack) ?? []);
	const queue = $derived(tracks.filter((track) => track !== null));
	async function play(start = 0) {
		if (!queue.length || pending) return;
		error = '';
		pending = true;
		try {
			await onplay(queue, start);
		} catch (cause) {
			error = errorMessage(cause);
		} finally {
			pending = false;
		}
	}
</script>

<div class="preview-items">
	{#each mixes.slice(0, display.limit) as entry (entry.id)}
		{@const artwork = entry.tracks.map((row) => shelfAlbum(row.album).art).find((art) => !!art)}
		<PreviewItem
			{session}
			title={entry.name}
			subtitle={entry.yours +
				' ' +
				tr('in your library', '曲がライブラリ内') +
				' · ' +
				entry.new +
				' ' +
				tr('new', '曲が新規')}
			coverSeed={entry.id}
			{artwork}
			onclick={() => {
				selected = selected === entry.id ? null : entry.id;
				error = '';
			}}
		/>
	{/each}
</div>
{#if mix}
	<section aria-label={mix.name}>
		<header>
			<h3>{mix.name}</h3>
			<button class="secondary" disabled={!queue.length || pending} onclick={() => play()}
				>{tr('Play mix', 'ミックスを再生')}</button
			>
		</header>
		{#if !queue.length}<p>
				{tr(
					'This mix has no tracks in your library yet.',
					'このミックスの曲はまだライブラリにありません。'
				)}
			</p>{/if}
		<ol>
			{#each mix.tracks as row, index ([row.local_track_id || row.recording_mbid || row.album.musicbrainz_id || row.title, index].join('|'))}
				{@const track = tracks[index]}
				{@const album = shelfAlbum(row.album)}
				<li>
					{#if track}
						<button class="song" disabled={pending} onclick={() => play(queue.indexOf(track))}
							><strong>{row.title}</strong><small>{row.artist_name}</small></button
						>
					{:else if album.localId || album.group}
						<button class="song" onclick={() => onopen(album)}
							><strong>{row.title}</strong><small
								>{row.artist_name} · {tr('View album', 'アルバムを表示')}</small
							></button
						>
					{:else}<span>{row.title} · {row.artist_name}</span>{/if}
					{#if row.artist_name && row.title}<DiscoverSample {session} {active} song={{ title: row.title, artist: row.artist_name }} />{/if}
				</li>
			{/each}
		</ol>
		{#if error}<p role="alert">{error}</p>{/if}
	</section>
{/if}

<style>
	header {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: var(--gap);
	}
	h3 {
		margin: 0;
		min-width: 0;
		overflow-wrap: anywhere;
	}
	ol {
		padding-inline-start: 1.8rem;
	}
	li::marker,
	small {
		color: var(--muted);
	}
	.song {
		display: grid;
		text-align: start;
		width: 100%;
		padding: 0.45rem 0;
		min-height: 44px;
		color: var(--text);
	}
</style>
