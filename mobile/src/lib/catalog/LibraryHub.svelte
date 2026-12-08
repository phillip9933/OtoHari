<script lang="ts">
	import { tr, uiText, uiFormat } from '../i18n';
	import { tick, untrack } from 'svelte';
	import DetailSwipe from './DetailSwipe.svelte';
	import type { SwipeDirection } from '../player/swipeTracks';
	import {
		ChevronLeft,
		ChevronRight,
		ListMusic,
		ListVideo,
		UsersRound,
		Disc3,
		Music2,
		Tags,
		AudioLines,
		ListFilter,
		History,
		CalendarPlus,
		CalendarDays,
		Download
	} from '@lucide/svelte';
	import type { Session } from '../connection';
	import type { Album, OnPlay } from './catalog';
	import type { Playlist } from './playlists';
	import type { DiscoverArtistRef } from './discovery';
	import type { PlayerTrack } from '../player';
	import BoardView from '../boards/BoardView.svelte';
	import { accountId, loadLayout, sectionTitle, type Section } from '../boards/layout';
	import {
		categories,
		type Category,
		type BrowseItem,
		type DeviceCollection
	} from './libraryBrowse';
	import LibraryBrowser from './LibraryBrowser.svelte';
	import LibraryGroup from './LibraryGroup.svelte';
	import MixBuilder from './MixBuilder.svelte';
	import SavedQueues from '../player/SavedQueues.svelte';
	import { catalogSource } from './catalogSource.svelte';
	import { availableTracks, type Availability } from '../offline/library';
	import { readAvailability, saveAvailability } from './browsePreferences';
	let {
		session,
		active,
		onopen,
		onartist,
		onlocal,
		onplaylist,
		ongenre,
		onplay,
		onoffline,
		initialCategory
	}: {
		session: Session;
		active: boolean;
		onopen: (album: Album, list?: readonly Album[]) => void;
		onartist: (a: DiscoverArtistRef) => void;
		onlocal: (artist: { id: string; name: string }, list?: readonly { id: string; name: string }[]) => void;
		onplaylist: (p: Playlist) => void;
		ongenre: (s: string) => void;
		onplay: OnPlay;
		initialCategory?: Category;
		onoffline?: () => void;
	} = $props();
	const icons = {
		Playlists: ListMusic,
		Artists: UsersRound,
		Albums: Disc3,
		Tracks: Music2,
		Genres: Tags
	};
	let browser = $state<LibraryBrowser>(),
		group = $state<LibraryGroup>();
	let availability = $state(untrack(() => readAvailability(session)));
	function chooseAvailability(value: Availability) {
		availability = value;
		saveAvailability(session, value);
	}
	export function getPlaybackAvailability() {
		if (detail) return group?.getPlaybackAvailability() ?? browser?.getPlaybackAvailability();
		return current === 'sections'
			? board?.getPlaybackAvailability()
			: browser?.getPlaybackAvailability();
	}
	export function getHeader() {
		return detail ? undefined : browser?.getHeader();
	}
	export function getActiveCategory() {
		return current && current !== 'sections' ? current : undefined;
	}
	let current = $state<Category | 'sections' | ''>(untrack(() => initialCategory ?? '')),
		board = $state<BoardView>(),
		root: HTMLElement;
	let shortcut = $state<Section>();
	let shortcuts = $state<Section[]>([]),
		owner = $state('');
	const source = catalogSource(() => session, () => active && !current, () => false);
	const downloaded = $derived(source.inventory ? availableTracks(source.inventory) : undefined);
	let recapTrigger = $state<HTMLButtonElement>();
	$effect(() => {
		if (current || !active) return;
		const account = session;
		let live = true;
		owner = '';
		shortcuts = [];
		void accountId(account)
			.then((user) => {
				if (live) {
					owner = user;
					shortcuts = loadLayout(account.serverUrl, user, 'library').filter(
						(s) =>
							!s.hidden &&
							(s.filter || s.id === 'library-recently-added' || s.id === 'library-recently-played')
					);
				}
			})
			.catch(() => {
				/* The category directory also works without a resolved account. */
			});
		return () => {
			live = false;
		};
	});
	let detail = $state<{
		item: BrowseItem;
		tracks: PlayerTrack[];
		offline: boolean;
		collection?: DeviceCollection;
		neighbors?: readonly BrowseItem[];
	} | null>(null);
	let savedScroll = 0,
		detailScroll = 0;
	function scroll(y: number) {
		void tick().then(() => root.closest('main')?.scrollTo(0, y));
	}
	function enter(c: typeof current, section?: Section) {
		shortcut = section;
		savedScroll = root.closest('main')?.scrollTop ?? 0;
		current = c;
		scroll(0);
	}
	function openRecaps(trigger: HTMLButtonElement) {
		savedScroll = root.closest('main')?.scrollTop ?? 0;
		recapTrigger = trigger;
	}
	async function closeRecaps() {
		const trigger = recapTrigger;
		recapTrigger = undefined;
		await tick();
		if (trigger?.isConnected && active && !recapTrigger) {
			root.closest('main')?.scrollTo(0, savedScroll);
			trigger.focus({ preventScroll: true });
		}
	}
	export function goBack() {
		if (recapTrigger) {
			void closeRecaps();
			return true;
		}
		if (!current) return false;
		if (detail) {
			detail = null;
			scroll(detailScroll);
			return true;
		}
		if (current === 'sections' && board?.goBack()) return true;
		return leave();
	}
	function leave() {
		current = '';
		shortcut = undefined;
		scroll(savedScroll);
		return true;
	}
	function localDetail(
		item: BrowseItem,
		tracks: PlayerTrack[],
		offline: boolean,
		collection?: DeviceCollection,
		neighbors?: readonly BrowseItem[]
	) {
		detailScroll = root.closest('main')?.scrollTop ?? 0;
		detail = { item, tracks, offline, collection, neighbors };
		scroll(0);
	}
	function prepareDetailSwipe(direction: SwipeDirection) {
		const entry = detail;
		if (!entry?.neighbors || document.querySelector('dialog[open]')) return;
		const index = entry.neighbors.findIndex((row) => row.id === entry.item.id);
		if (index < 0) return;
		const item = entry.neighbors[index + (direction === 'next' ? 1 : -1)];
		const tracks = item?.localTracks;
		if (!tracks) return;
		return () => {
			if (!active || detail !== entry || document.querySelector('dialog[open]')) return false;
			detail = { ...entry, item, tracks };
			scroll(0);
			return true;
		};
	}

</script>

<div bind:this={root} hidden={!!recapTrigger}>
	{#if current === 'sections' && shortcut}
		<BoardView
			onrootback={leave}
			initialSection={shortcut}
			bind:this={board}
			board="library"
			{session}
			{active}
			{onopen}
			{onartist}
			{onlocal}
			{onplaylist}
			{ongenre}
			{onplay}
		/>
	{:else if current && current !== 'sections'}
		<div hidden={!!detail}>
			{#key current}<LibraryBrowser
					bind:this={browser}
					{session}
					category={current}
					{availability}
					{chooseAvailability}
					observeDevice={active}
					active={active && !detail}
					{onopen}
					{onlocal}
					{onplaylist}
					{onplay}
					ondetail={localDetail}
					onback={goBack}
				/>{/key}
		</div>
		{#if detail}
			{#if !/^Albums:|^Artists:/.test(detail.item.id)}<button
					class="back"
					aria-label={tr('Back to ' + current, uiText(current) + 'に戻る')}
					onclick={goBack}><ChevronLeft size={18} />{uiText(current)}</button
				>{/if}
			<DetailSwipe prepare={active && detail.neighbors && detail.neighbors.length > 1 ? prepareDetailSwipe : undefined}>
				{#key detail.item.id}<LibraryGroup
					onback={goBack}
					backLabel={tr('Back to ' + current, uiText(current) + 'に戻る')}
					bind:this={group}
					source={browser?.getDeviceSource()}
					initialAvailability={availability}
					collection={detail.collection}
					{session}
					{active}
					{onplay}
					item={detail.item}
					tracks={detail.tracks}
					offline={detail.offline}
				/>{/key}
			</DetailSwipe>
		{/if}
	{:else}
		<h1>{uiText('Library')}</h1>
		<nav class="index" aria-label={uiText('Library categories')}>
			{#each categories as cat (cat)}
				{@const Icon = icons[cat]}
				<button
					aria-label={uiFormat('Browse {name}', { name: uiText(cat) })}
					onclick={() => enter(cat)}
					><span class="mark"><Icon size={23} strokeWidth={1.8} /></span><strong
						>{uiText(cat)}</strong
					><ChevronRight size={18} /></button
				>
			{/each}
		</nav>
		<div class="secondary-links">
			{#if owner && source.ready}
				<MixBuilder {session} {owner} {onplay} offline={source.useDevice} available={downloaded}>
					{#snippet trigger(open)}
						<button onclick={open}><AudioLines size={20} aria-hidden="true" />
							{tr('Mix Builder', 'ミックスを作る')}<ChevronRight size={16} />
						</button>
					{/snippet}
				</MixBuilder>
			{/if}
			{#key session}
				<SavedQueues {session}>
					{#snippet trigger(open)}
						<button onclick={open}><ListVideo size={20} aria-hidden="true" />
							{tr('Saved queues', '保存済みキュー')}<ChevronRight size={16} />
						</button>
					{/snippet}
				</SavedQueues>
			{/key}
			{#if onoffline}
				<button onclick={onoffline}
					><Download size={20} />{uiText('Offline music')}<ChevronRight size={16} /></button
				>
			{/if}
			<button onclick={(event) => openRecaps(event.currentTarget)}
				><CalendarDays size={20} aria-hidden="true" />{uiText('Your Year')}<ChevronRight
					size={16}
				/></button
			>
			{#each shortcuts as section (section.id)}
				{@const Icon = section.filter
					? ListFilter
					: section.id === 'library-recently-added'
						? CalendarPlus
						: History}
				<button onclick={() => enter('sections', section)}
					><Icon size={20} />{sectionTitle(section)}<ChevronRight size={16} /></button
				>
			{/each}
		</div>
	{/if}
</div>

{#if recapTrigger}
	{#await import('../year/YearStory.svelte')}
		<p role="status">{uiText('Loading your year…')}</p>
		<button class="back" onclick={closeRecaps}><ChevronLeft size={18} />{uiText('Back')}</button>
	{:then story}
		<story.default
			{session}
			{active}
			initialView="history"
			onplay={(tracks, index) => onplay(tracks, index, undefined, 'current')}
			onclose={closeRecaps}
		/>
	{:catch}
		<p role="alert">{uiText('Could not load your recap.')}</p>
		<button class="back" onclick={closeRecaps}><ChevronLeft size={18} />{uiText('Back')}</button>
	{/await}
{/if}

<style>
	.index,
	.secondary-links {
		display: grid;
	}
	.index button,
	.secondary-links button,
	.back {
		display: flex;
		gap: 0.75rem;
		align-items: center;
		min-height: 48px;
		text-align: start;
	}
	.index button {
		min-height: 4.2rem;
		width: 100%;
		border-bottom: 1px solid var(--line);
		padding: 0.35rem 0.2rem;
	}
	.index strong {
		flex: 1;
		font-size: 1.08rem;
		font-weight: 620;
	}
	.mark {
		width: 2.65rem;
		height: 2.65rem;
		display: grid;
		place-items: center;
		background: var(--raised);
		color: var(--accent);
		border-radius: var(--radius);
	}
	.index button > :global(svg),
	.secondary-links button > :global(svg:last-child) {
		color: var(--muted);
	}
	.secondary-links {
		margin-top: 1.25rem;
	}
	.secondary-links button {
		width: 100%;
		font-weight: 550;
	}
	.secondary-links button > :global(svg:last-child) {
		margin-inline-start: auto;
	}
	.back {
		color: var(--muted);
	}
</style>
