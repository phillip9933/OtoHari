<script lang="ts">
	import { SvelteSet } from 'svelte/reactivity';
	import { tr, uiText } from '../i18n';
	import type { Session } from '../connection';
	import type { Preview } from '../boards/display';
	import CatalogSample from './CatalogSample.svelte';
	import PreviewItem from '../boards/PreviewItem.svelte';
	import { errorMessage, type Album } from './catalog';
	import type { ShelfRelease } from './discoverShelves';
	import { shelfAlbum } from './discoverShelves';
	import { newArtistReleases } from './discoveryWidgets';

	let {
		session,
		display,
		onopen,
		refreshRevision
	}: {
		session: Session;
		display: Preview;
		refreshRevision: number;
		onopen: (album: Album) => void;
	} = $props();
	let rows = $state<ShelfRelease[]>([]),
		cursor = $state<string | null>(),
		busy = $state(true),
		error = $state('');
	let controller: AbortController;
	let retryCursor: string | undefined;
	async function load(account: Session, signal: AbortSignal, after?: string) {
		busy = true;
		error = '';
		try {
			const page = await newArtistReleases(account, after, signal);
			if (signal.aborted) return;
			const result = after ? [...rows] : [];
			const seen = new SvelteSet(
				result.map((row) => row.album.musicbrainz_id || row.album.local_id)
			);
			for (const item of page.items) {
				const key = item.album.musicbrainz_id || item.album.local_id;
				if (key && seen.has(key)) continue;
				if (key) seen.add(key);
				result.push(item);
			}
			rows = result;
			cursor = page.next_cursor && page.next_cursor !== after ? page.next_cursor : null;
		} catch (cause) {
			if (!signal.aborted) {
				retryCursor = after;
				error = errorMessage(cause);
			}
		} finally {
			if (!signal.aborted) busy = false;
		}
	}
	let previous: Session | undefined;
	$effect(() => {
		const account = session;
		void refreshRevision;
		if (previous !== account) {
			rows = [];
			cursor = undefined;
		}
		previous = account;
		controller = new AbortController();
		const attempt = controller;
		void load(account, attempt.signal);
		return () => attempt.abort();
	});
</script>

<div class="preview-items">
	{#each rows.slice(0, display.limit) as row, index (row.album.musicbrainz_id || row.album.local_id || [row.album.title, index].join('|'))}
		{@const album = shelfAlbum(row.album)}
		<PreviewItem
			{session}
			title={album.title}
			subtitle={album.artist}
			artwork={album.art}
			detail={[row.album.release_date, row.secondary_kind, row.reason].filter(Boolean).join(' · ')}
			coverSeed={album.localId || album.group || album.title}
			onclick={album.group || album.localId ? () => onopen(album) : undefined}
		>{#snippet actions()}{#if !album.localId && !album.inLibrary && album.artist}
			<CatalogSample {session} active {album}/>{/if}{/snippet}</PreviewItem>
	{/each}
</div>
{#if error}<p role="alert">{error}</p>{/if}
{#if busy}<p role="status">{uiText('Loading…')}</p>
{:else if error || cursor}<button
		class="text-button"
		onclick={() => load(session, controller.signal, error ? retryCursor : cursor || undefined)}
		>{error ? uiText('Try again') : tr('More releases', 'リリースをさらに表示')}</button
	>
{:else if !rows.length}<p>
		{tr('No new releases from your artists yet.', 'アーティストの新着リリースはまだありません。')}
	</p>{/if}
