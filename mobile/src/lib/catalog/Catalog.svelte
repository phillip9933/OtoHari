<script lang="ts">
	import { uiText } from '../i18n';
	import { onMount, tick, untrack } from 'svelte';
	import type { Category } from './libraryBrowse';
	import type { OnlineCredit } from '../player/related';
	import { librarySelectionBack } from './librarySelection.svelte';
	import type { Session } from '../connection';
	import { mirrorSmartPlaylists } from './carSmartPlaylists';
	import { mirrorHomePins } from './launcherShortcuts';
	import type { Album, CatalogTab, OnPlay, SearchArtist } from './catalog';
	import DetailSwipe from './DetailSwipe.svelte';
	import type { SwipeDirection } from '../player/swipeTracks';
	import BoardView from '../boards/BoardView.svelte';
	import LibraryHub from './LibraryHub.svelte';
	import DiscoverArtist from './DiscoverArtist.svelte';
	import LocalArtistDetail, { type LocalArtist } from './LocalArtistDetail.svelte';
	import type { DiscoverArtistRef } from './discovery';
	import PlaylistDetail from './PlaylistDetail.svelte';
	import type { Playlist } from './playlists';
	import GenreDetail from './GenreDetail.svelte';
	import Search from './Search.svelte';
	import Requests from './Requests.svelte';
	import { playBuild } from '../distribution';
	import AlbumDetail from './AlbumDetail.svelte';

	let {
		session,
		active,
		tab,
		onplay,
		onnavigate,
		onoffline,
		initialCategory,
		onsearch,
		initialSearch = '',
		initialCredit,
		onreturn
	}: {
		session: Session;
		active: boolean;
		tab: CatalogTab;
		onplay: OnPlay;
		onoffline?: () => void;
		initialCategory?: Category;
		initialSearch?: string;
		onsearch?: (term: string) => void;
		initialCredit?: OnlineCredit;
		onreturn?: () => void;
		onnavigate: (tab: CatalogTab) => void;
	} = $props();
	const dismissSelection = librarySelectionBack();
	$effect(() => mirrorHomePins(session));
	$effect(() => mirrorSmartPlaylists(session));
	let boardView = $state<BoardView>();
	let hub = $state<LibraryHub>();
	let searchView = $state<Search>();
	type Detail =
		| { kind: 'album'; value: Album }
		| { kind: 'local'; value: LocalArtist }
		| { kind: 'artist'; value: DiscoverArtistRef }
		| { kind: 'playlist'; value: Playlist }
		| { kind: 'genre'; value: string };
	type Entry = {
		key: number;
		detail: Detail;
		offset: number;
		origin?: { items: Detail[]; index: number };
	};
	const views: Record<number, AlbumDetail | PlaylistDetail | undefined> = {};
	let serial = 0;
	let pages = $state.raw<Entry[]>(
		untrack(() =>
			initialCredit
				? [
						{
							key: serial++,
							detail:
								initialCredit.kind === 'album'
									? { kind: 'album', value: initialCredit.album }
									: { kind: 'local', value: initialCredit.artist },
							offset: 0
						}
					]
				: []
		)
	);
	const current = $derived(pages.at(-1));
	const inside = $derived(!!current);
	export function getPlaybackAvailability() {
		if (current) return views[current.key]?.getPlaybackAvailability();
		return tab === 'library'
			? hub?.getPlaybackAvailability()
			: tab === 'search'
				? searchView?.getPlaybackAvailability()
				: boardView?.getPlaybackAvailability();
	}
	export function getActiveCategory() {
		return tab === 'library' ? hub?.getActiveCategory() : undefined;
	}
	export function getHeader() {
		return tab === 'library' && !inside ? hub?.getHeader() : undefined;
	}
	export function backToBoard() {
		return tab === 'library' ? (hub?.goBack() ?? false) : (boardView?.goBack() ?? false);
	}
	let term = $state(untrack(() => initialSearch));
	let root: HTMLElement;
	function move(offset: number, focus = true) {
		void tick().then(() => {
			const main = root?.closest('main');
			main?.scrollTo(0, offset);
			if (focus) main?.focus({ preventScroll: true });
		});
	}
	function enter(detail: Detail, list?: Detail[], index = -1) {
		const origin = list && index >= 0 && list.length > 1 ? { items: list, index } : undefined;
		pages = [
			...pages,
			{ key: serial++, detail, origin, offset: root.closest('main')?.scrollTop ?? 0 }
		];
		move(0);
	}
	function replace(entry: Entry) {
		pages = [...pages.slice(0, -1), entry];
		move(0);
	}
	function prepareSwipe(direction: SwipeDirection) {
		const entry = current;
		if (!entry?.origin || document.querySelector('dialog[open]')) return;
		const { items, index } = entry.origin;
		const target = index + (direction === 'next' ? 1 : -1);
		const detail = items[target];
		if (!detail) return;
		return () => {
			if (!active || current !== entry || document.querySelector('dialog[open]')) return false;
			replace({ ...entry, detail, origin: { items, index: target } });
			return true;
		};
	}
	function open(item: Album, albums?: readonly Album[]) {
		enter(
			{ kind: 'album', value: item },
			albums?.map((value) => ({ kind: 'album', value })),
			albums?.findIndex((album) => (album.localId || album.group) === (item.localId || item.group))
		);
	}
	function openGenre(value: string) {
		enter({ kind: 'genre', value });
	}
	function openPlaylist(value: Playlist) {
		enter({ kind: 'playlist', value });
	}
	function openArtist(artist: DiscoverArtistRef, list?: readonly DiscoverArtistRef[]) {
		const detail = (value: DiscoverArtistRef): Detail =>
			value.localOnly
				? { kind: 'local', value: { id: value.id, name: value.name } }
				: { kind: 'artist', value };
		enter(
			detail(artist),
			list?.map(detail),
			list?.findIndex((item) => item.id === artist.id)
		);
	}
	function openLocal(item: LocalArtist, artists?: readonly LocalArtist[]) {
		enter(
			{ kind: 'local', value: item },
			artists?.map((value) => ({ kind: 'local', value })),
			artists?.findIndex((artist) => artist.id === item.id)
		);
	}
	function searchArtist(artist: SearchArtist): Detail | undefined {
		if (artist.mbid)
			return {
				kind: 'artist',
				value: {
					id: artist.mbid,
					name: artist.name,
					localId: artist.localId,
					disambiguation: artist.disambiguation,
					typeInfo: artist.typeInfo
				}
			};
		if (artist.localId)
			return {
				kind: 'local',
				value: { id: artist.localId, name: artist.name, disambiguation: artist.disambiguation }
			};
	}
	function openSearchArtist(item: SearchArtist, artists?: readonly SearchArtist[]) {
		const detail = searchArtist(item);
		if (!detail) return;
		const candidates = artists?.filter((artist) => artist.mbid || artist.localId);
		enter(
			detail,
			candidates?.flatMap((artist) => searchArtist(artist) ?? []),
			candidates?.indexOf(item)
		);
	}
	function back() {
		const entry = current;
		if (!entry) return;
		if (initialCredit && pages.length === 1) onreturn?.();
		else {
			pages = pages.slice(0, -1);
			move(entry.offset);
		}
	}

	function systemBack(event: Event) {
		if (!active || event.defaultPrevented || document.querySelector('dialog[open]')) return;
		if (dismissSelection()) event.preventDefault();
		else if (inside) {
			event.preventDefault();
			back();
		} else if ((tab === 'library' && hub?.goBack()) || (tab === 'search' && searchView?.goBack()))
			event.preventDefault();
	}

	onMount(() => {
		window.addEventListener('dn-back', systemBack);
		return () => window.removeEventListener('dn-back', systemBack);
	});
	function showRequests() {
		if (playBuild) return;
		if (!initialCredit) back();
		onnavigate('requests');
	}
</script>

<section bind:this={root} class="catalog" data-part="catalog">
	<div hidden={inside}>
		{#if tab === 'library'}
			<LibraryHub
				bind:this={hub}
				{initialCategory}
				{session}
				active={active && !inside}
				{onoffline}
				onopen={open}
				onartist={openArtist}
				onlocal={openLocal}
				onplaylist={openPlaylist}
				ongenre={openGenre}
				{onplay}
			/>
		{:else if tab === 'home' || tab === 'discover'}
			<BoardView
				bind:this={boardView}
				board={tab}
				{session}
				active={active && !inside}
				onopen={open}
				onartist={openArtist}
				onlocal={openLocal}
				onplaylist={openPlaylist}
				ongenre={openGenre}
				{onplay}
			/>
		{:else if tab === 'search'}{#key session}<Search
					bind:this={searchView}
					active={active && !inside}
					{session}
					onopen={open}
					onartist={openSearchArtist}
					{onplay}
					onplaylist={openPlaylist}
					ongenre={openGenre}
					bind:term
				/>{/key}
		{:else if !playBuild}<Requests {session} foreground={active && !inside} onopen={open} />{/if}
	</div>
	{#each pages as entry, depth (entry.key)}
		{@const detail = entry.detail}
		{@const foreground = active && current === entry}
		{@const originPage = !!initialCredit && entry.key === pages[0]?.key}
		<DetailSwipe hidden={current !== entry} prepare={foreground && entry.origin ? prepareSwipe : undefined}>
			{#key detail}
				{#if detail.kind === 'genre'}
					<button class="text-button" onclick={back}>
						{uiText('Back to')}
						{tab === 'search' ? uiText('search') : uiText('sections')}
					</button>
					<GenreDetail
						active={foreground}
						{session}
						name={detail.value}
						onopen={open}
						onartist={openArtist}
						{onplay}
					/>
				{:else if detail.kind === 'local'}
					<LocalArtistDetail
						{session}
						artist={detail.value}
						backLabel={originPage
							? 'Back to Now Playing'
							: pages[depth - 1]?.detail.kind === 'album'
								? 'Back to album'
								: undefined}
						active={foreground}
						onopen={open}
						onartist={openLocal}
						ondiscover={openArtist}
						{onsearch}
						{onplay}
						onback={back}
					/>
				{:else if detail.kind === 'artist'}
					<DiscoverArtist
						{session}
						{onplay}
						artist={detail.value}
						active={foreground}
						library={tab === 'library'}
						onopen={open}
						onback={back}
					/>
				{:else if detail.kind === 'album'}
					<AlbumDetail
						bind:this={views[entry.key]}
						{foreground}
						album={detail.value}
						backLabel={originPage ? 'Back to Now Playing' : undefined}
						{session}
						{onplay}
						oncopy={(value) => replace({ ...entry, detail: { kind: 'album', value } })}
						onartist={openLocal}
						onback={back}
						onrequests={showRequests}
					/>
				{:else}
					<PlaylistDetail
						bind:this={views[entry.key]}
						active={foreground}
						{session}
						playlist={detail.value}
						{onplay}
						onback={back}
						backLabel={tab === 'home'
							? uiText('Back to') + ' ' + uiText('Home')
							: tab === 'search'
								? 'Back to search'
								: undefined}
					/>
				{/if}
			{/key}
		</DetailSwipe>
	{/each}
</section>

<style>
	.catalog {
		min-width: 0;
	}
	.catalog :global(h1) {
		margin-block: 0.35rem 1.2rem;
	}
	.catalog :global(h2) {
		margin: 1.4rem 0 0.75rem;
		font-size: 1.1rem;
		font-weight: 650;
	}
	.catalog :global(p) {
		line-height: 1.5;
		color: var(--muted);
	}
	.catalog :global([role='alert']) {
		color: var(--text);
	}
	.catalog :global(input[type='search']) {
		display: block;
		width: 100%;
		max-width: 100%;
	}
	.catalog :global(.secondary),
	.catalog :global(.primary) {
		display: flex;
		flex-wrap: wrap;
		width: fit-content;
		align-items: center;
		justify-content: center;
		gap: 0.4rem;
	}
</style>
