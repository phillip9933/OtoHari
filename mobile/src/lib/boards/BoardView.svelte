<script lang="ts">
	import { uiText, tr } from '../i18n';
	import { onMount, untrack } from 'svelte';
	import { prepareBoardLayout } from './sectionVisibility';
	import { revealScreen } from '../appearance/interface';
	import {
		ArrowLeft,
		ChevronRight,
		PanelsTopLeft,
		Download,
		ListFilterPlus,
		RefreshCw
	} from '@lucide/svelte';
	import type { Session } from '../connection';
	import { catalogSource } from '../catalog/catalogSource.svelte';
	import { availableTracks } from '../offline/library';
	import { errorMessage } from '../catalog/catalog';
	import type { BrowseItem } from '../catalog/libraryBrowse';
	import LibraryGroup from '../catalog/LibraryGroup.svelte';
	import LibraryShelf from './LibraryShelf.svelte';
	import { shelfRows } from './shelfLibrary';
	import type { Album, OnPlay } from '../catalog/catalog';
	import type { DiscoverArtistRef } from '../catalog/discovery';
	import type { Playlist } from '../catalog/playlists';
	import FilterSectionDialog from './FilterSectionDialog.svelte';
	import { type LibraryFilter, type FilterSection } from './filteredSections';
	import SelectionHost from '../catalog/SelectionHost.svelte';
	import LibraryWidget from '../catalog/LibraryWidget.svelte';
	import DiscoveryWidget from '../catalog/DiscoveryWidget.svelte';
	import DiscoverHistory from '../appearance/DiscoverHistory.svelte';
	import { refreshRecommendations } from '../catalog/discoveryWidgets';
	import type { Preview } from './display';
	import PreviewViewport from './PreviewViewport.svelte';
	import HomePins from './HomePins.svelte';
	import MixBuilder from '../catalog/MixBuilder.svelte';
	import YearCard from '../year/YearCard.svelte';
	import YearHomeBanner from '../year/YearHomeBanner.svelte';
	import type { HomeRecap } from '../year/yearIndex';
	import {
		accountId,
		boardNames,
		loadLayout,
		sectionTitle,
		yearReviewWidget,
		saveLayout,
		type Board,
		type Section
	} from './layout';

	let {
		board,
		session,
		active,
		onopen,
		onartist,
		ongenre,
		onlocal,
		onplaylist,
		onplay,
		onrootback,
		initialSection,
		onoffline
	}: {
		board: Board;
		session: Session;
		active: boolean;
		onopen: (album: Album) => void;
		ongenre?: (name: string) => void;
		onartist: (a: DiscoverArtistRef) => void;
		onlocal: (a: { id: string; name: string }) => void;
		onplaylist: (p: Playlist) => void;
		onplay: OnPlay;
		onoffline?: () => void;
		onrootback?: () => void;
		initialSection?: Section;
	} = $props();
	let owner = $state(''),
		sections = $state<Section[]>([]),
		error = $state('');
	const visibleSections = $derived(sections.filter((item) => !item.hidden));
	$effect(() => {
		if (!active || !owner || board === 'library' || !source.ready || source.useDevice) return;
		const request = new AbortController();
		const page = board,
			account = session,
			user = owner;
		void prepareBoardLayout(account, user, page, request.signal)
			.then(() => {
				if (!request.signal.aborted) sections = loadLayout(account.serverUrl, user, page);
			})
			.catch(() => {
				/* Older servers and offline devices use their saved layout. */
			});
		return () => request.abort();
	});
	let newFilter = $state<Partial<LibraryFilter> | null>(null);
	function createFilter(value: FilterSection) {
		const current = loadLayout(session.serverUrl, owner, board);
		saveLayout(
			session.serverUrl,
			owner,
			board,
			[...current, { id: value.id, preview: true, title: '', filter: value }],
			{ before: [], after: [value] }
		);
		newFilter = null;
		expanded = null;
		scroll(0);
	}
	let expanded = $state<Section | null>(untrack(() => initialSection ?? null));
	let openingRecap = $state.raw<HomeRecap>();
	let root: HTMLElement;
	let group = $state.raw<{ row: BrowseItem; section?: Section; device: boolean } | null>(null),
		groupScroll = 0;
	let groupView = $state<LibraryGroup>();
	const source = catalogSource(
		() => session,
		() => active,
		() => !!group?.device
	);
	const deviceShelves = $derived(source.useDevice || !!group?.device);
	const tracks = $derived(source.inventory ? availableTracks(source.inventory) : undefined);
	const localDetail = $derived(!!group && (group.device || source.useDevice));
	let detailRow = $state.raw<BrowseItem>(),
		detailError = $state(''),
		detailRetry = $state(0);
	$effect(() => {
		const detail = group,
			music = tracks;
		void detailRetry;
		if (!active || !detail?.section || !localDetail || !music) return;
		const request = new AbortController();
		detailError = '';
		void shelfRows(session, detail.section, music, request.signal).then(
			(rows) => {
				const match = rows.find(
					(row) =>
						row.id === detail.row.id ||
						(detail.row.genre !== undefined &&
							row.id === 'Genres:' + detail.row.genre.toLocaleLowerCase())
				);
				if (!request.signal.aborted) detailRow = match;
			},
			(e) => {
				if (!request.signal.aborted) detailError = errorMessage(e);
			}
		);
		return () => request.abort();
	});
	function openGroup(section: Section | undefined, row: BrowseItem) {
		groupScroll = root.closest('main')?.scrollTop ?? 0;
		group = { section, row, device: source.useDevice };
		detailRow = row;
		detailError = '';
		scroll(0);
	}
	export function getPlaybackAvailability() {
		if (groupView) return groupView.getPlaybackAvailability();
		return source.useDevice || group?.device ? 'offline' : undefined;
	}

	let refreshing = $state(false),
		refreshStatus = $state(''),
		refreshError = $state(''),
		discoveryRevision = $state(0);
	let refreshRequest: AbortController | undefined;
	async function refreshDiscover() {
		if (refreshing || deviceShelves) return;
		const request = new AbortController();
		refreshRequest = request;
		refreshing = true;
		refreshStatus = '';
		refreshError = '';
		try {
			await refreshRecommendations(session, request.signal);
			if (request.signal.aborted) return;
			discoveryRevision++;
			refreshStatus = tr('Recommendations refreshed.', 'おすすめを更新しました。');
		} catch (cause) {
			if (!request.signal.aborted) refreshError = errorMessage(cause);
		} finally {
			if (request === refreshRequest) refreshing = false;
		}
	}
	let offset = 0;
	let live = false;
	async function load() {
		error = '';
		try {
			if (!session.userId && !navigator.onLine) throw Error('Reconnect to identify this listener.');
			const id = await accountId(session);
			if (!live) return;
			sections = loadLayout(session.serverUrl, id, board);
			owner = id;
		} catch {
			if (live) error = 'Could not load your layout. Check your connection and try again.';
		}
	}
	onMount(() => {
		live = true;
		void load();
		function changed(event: Event) {
			const d = (
				event as CustomEvent<{
					server: string;
					user: string;
					board: string;
					filtersChanged?: boolean;
				}>
			).detail;
			if (
				d.server !== session.serverUrl ||
				d.user !== owner ||
				(d.board !== board && !d.filtersChanged)
			)
				return;
			sections = loadLayout(session.serverUrl, owner, board);
			if (expanded && !(board === 'home' && expanded.id === yearReviewWidget.id))
				expanded = sections.find((s) => s.id === expanded?.id) ?? null;
		}
		window.addEventListener('dn-layout-change', changed);
		return () => {
			refreshRequest?.abort();
			window.removeEventListener('dn-layout-change', changed);
			live = false;
		};
	});
	let returnFocus: HTMLElement | undefined;
	function scroll(y: number, focus?: HTMLElement) {
		revealScreen({
			content: root,
			restore: () => {
				const main = root.closest('main');
				main?.scrollTo(0, y);
				(focus?.isConnected ? focus : main)?.focus({ preventScroll: true });
			}
		});
	}
	function enter(item: Section, trigger?: HTMLElement, recap?: HomeRecap) {
		openingRecap = recap;
		returnFocus = trigger;
		offset = root.closest('main')?.scrollTop ?? 0;
		expanded = item;
		scroll(0);
	}
	export function goBack() {
		if (group) {
			group = null;
			detailRow = undefined;
			scroll(groupScroll);
			return true;
		}
		if (!expanded) return false;
		if (initialSection && onrootback) {
			onrootback();
			return true;
		}
		expanded = null;
		openingRecap = undefined;
		scroll(offset, returnFocus);
		returnFocus = undefined;
		return true;
	}
</script>

{#snippet widget(item: Section, full: boolean, display: Preview)}
	{#if deviceShelves && (item.id.startsWith('discover-') || item.id === 'library-recently-played')}
		<p>
			{item.id === 'library-recently-played'
				? uiText('Connect to DroppedNeedle to view your listening history.')
				: uiText('Connect to DroppedNeedle to load this Discover section.')}
		</p>
	{:else if deviceShelves || item.id === 'library-genres'}
		{#if !deviceShelves || tracks}<LibraryShelf
				section={item}
				{display}
				expanded={full}
				{session}
				tracks={deviceShelves ? tracks : undefined}
				active={active && !group && (full || !expanded)}
				onopen={(row) => openGroup(item, row)}
				{onplay}
			/>
		{:else if !source.storageError}<p role="status">{uiText('Opening saved music…')}</p>{/if}
	{:else if item.id.startsWith('library-')}
		<LibraryWidget
			filter={item.filter}
			onsavefilters={board !== 'discover' ? (config) => (newFilter = config) : undefined}
			id={item.id}
			{session}
			{onopen}
			onartist={onlocal}
			{onplaylist}
			{onplay}
			active={active && !group && (full || !expanded)}
			expanded={full}
			{display}
			onexpand={() => enter(item)}
		/>
	{:else}
		<DiscoveryWidget
			refreshRevision={discoveryRevision}
			{ongenre}
			id={item.id}
			{session}
			{onopen}
			{onartist}
			{onplay}
			active={active && !group && (full || !expanded)}
			expanded={full}
			{display}
			onexpand={() => enter(item)}
		/>
	{/if}
{/snippet}

<div bind:this={root} data-board={board}>
	{#if source.policyIssue}<p role="alert">{source.policyIssue}</p>
		<button class="text-button" onclick={source.retryPolicy}
			>{uiText('Retry offline settings')}</button
		>
	{:else if !source.ready}<p role="status">{uiText('Opening sections…')}</p>
	{:else}
		{#if group}
			{#if !/^Albums:|^Artists:/.test(group.row.id)}<button class="text-button" onclick={goBack}
					><ArrowLeft size={17} />
					{uiText('Back to')}
					{expanded ? sectionTitle(expanded) : uiText(boardNames[board])}</button
				>{/if}
			{#if detailError || source.storageError}<p role="alert">
					{detailError || source.storageError}
				</p>
				<button
					class="text-button"
					onclick={() => {
						detailRetry++;
						source.retryStorage();
					}}>{uiText('Retry collection')}</button
				>{/if}
			{#key group.row.id + localDetail}
				<LibraryGroup
					bind:this={groupView}
					onback={goBack}
					backLabel={uiText('Back to') +
						' ' +
						(expanded ? sectionTitle(expanded) : uiText(boardNames[board]))}
					source={localDetail ? source : undefined}
					{session}
					{active}
					{onplay}
					item={localDetail
						? { ...group.row, localTracks: detailRow?.localTracks ?? [] }
						: group.row}
					tracks={localDetail ? (detailRow?.localTracks ?? []) : []}
					offline={localDetail}
				/>
			{/key}
		{/if}
		<div hidden={!!group}>
			{#if deviceShelves}<p class="source">{uiText('Music on this device')}</p>
				{#if source.storageError}<p role="alert">{source.storageError}</p>
					{#if session.userId}<button class="text-button" onclick={source.retryStorage}
							>{uiText('Retry device library')}</button
						>{/if}{/if}{/if}
			{#if expanded?.id === yearReviewWidget.id}
				{#await import('../year/YearStory.svelte')}
					<p role="status">{uiText('Loading your year…')}</p>
				{:then story}
					<story.default
						offer={openingRecap}
						{session}
						{active}
						onplay={(tracks, index) => onplay(tracks, index, undefined, 'current')}
						onclose={goBack}
					/>
				{:catch}
					<p role="alert">{uiText('Could not load your recap.')}</p>
					<button class="text-button" onclick={goBack}>{uiText('Back')}</button>
				{/await}
			{:else if expanded}
				<div class="detailbar">
					<button class="text-button" onclick={goBack}
						><ArrowLeft size={17} /> {uiText('Back to')} {uiText(boardNames[board])}</button
					>
				</div>
				{#if active && owner && board === 'discover' && expanded.id === 'discover-taste' && !deviceShelves && !group}
					<DiscoverHistory {session} discover />
				{/if}
				<SelectionHost
					{session}
					{onplay}
					active={active && !group}
					localOnly={deviceShelves}
					enabled={board === 'library' || (board === 'home' && expanded.id.startsWith('library-'))}
					scope={expanded.id + (deviceShelves ? '/device' : '/dn')}
					heading={sectionTitle(expanded)}
				>
					{@const selected = expanded}
					<PreviewViewport section={selected} expanded>
						{#snippet children(display)}{@render widget(selected, true, display)}{/snippet}
					</PreviewViewport>
				</SelectionHost>
			{/if}
			<div hidden={!!expanded} data-home-feed={board === 'home' ? '' : undefined}>
				{#if onrootback}<button class="text-button" onclick={onrootback}
						><ArrowLeft size={17} />{uiText('Back to Library')}</button
					>{/if}
				<SelectionHost
					{session}
					{onplay}
					active={active && !expanded && !group}
					localOnly={deviceShelves}
					enabled={board === 'library'}
					scope={board + (deviceShelves ? '/device' : '/dn')}
					heading={uiText(boardNames[board])}
				>
					{#snippet tools()}
						{#if board === 'discover' && !deviceShelves}
							<button
								class="board-action secondary"
								disabled={refreshing}
								onclick={refreshDiscover}
							>
								<RefreshCw size={17} />{tr('Refresh recommendations', 'おすすめを更新')}
							</button>
							{#if refreshing || refreshStatus}<small role="status"
									>{refreshing ? tr('Refreshing…', '更新中…') : refreshStatus}</small
								>{/if}
							{#if refreshError}<small role="alert">{refreshError}</small>{/if}
						{/if}
						{#if board === 'library'}
							{#if owner}<button class="board-action secondary" onclick={() => (newFilter = {})}
									><ListFilterPlus size={17} />{uiText('New filtered section')}</button
								>{/if}
							{#if onoffline}<button class="board-action secondary" onclick={onoffline}
									><Download size={17} />{uiText('Offline music')}</button
								>{/if}
						{/if}
					{/snippet}
					{#if owner && board === 'home' && !deviceShelves}
						{#key JSON.stringify([session.serverUrl, owner])}
							<YearHomeBanner
								{session}
								{owner}
								active={active && !expanded && !group}
								onopen={(offer, trigger) =>
									enter({ id: yearReviewWidget.id, title: '', preview: true }, trigger, offer)}
							/>
						{/key}
					{/if}
					{#if owner && board === 'home'}<HomePins
							onsmart={(rule) =>
								openGroup(undefined, {
									id: 'smart:' + rule.id,
									title: rule.name,
									subtitle: '',
									smart: rule
								})}
							{session}
							{owner}
							active={active && !expanded && !group}
							offline={deviceShelves}
							available={tracks}
							{onopen}
							{onartist}
							{onlocal}
							{onplaylist}
							{ongenre}
							{onplay}
							onnetworkerror={source.connectionFailed}
						/>{/if}
					{#if active && owner && board === 'discover' && !expanded && !deviceShelves && !group}
						<DiscoverHistory {session} discover />
					{/if}
					{#if owner && board === 'discover'}<MixBuilder
							{session}
							{owner}
							{onplay}
							offline={deviceShelves}
							available={tracks}
						/>{/if}
					{#if error}<p role="alert">{error}</p>
						<button class="text-button" onclick={load}>{uiText('Try again')}</button>
					{:else if !owner}<p role="status">{uiText('Loading layout…')}</p>
					{:else if !visibleSections.length}<div class="empty">
							<PanelsTopLeft size={28} />
							<p>
								{uiText('Choose sections for')}
								{uiText(boardNames[board])}
								{uiText('in Settings.')}
							</p>
						</div>
					{:else}
						{#each visibleSections as item (item.id)}
							<section
								class:shortcut={!item.preview}
								class="shelf"
								data-widget={item.id}
								aria-label={sectionTitle(item)}
							>
								{#if item.id === yearReviewWidget.id}
									<YearCard
										title={sectionTitle(item)}
										preview={item.preview}
										offline={deviceShelves}
										onopen={(trigger) => enter(item, trigger)}
									/>
								{:else}
									<h2>
										<button
											aria-label={tr('Browse ' + sectionTitle(item), sectionTitle(item) + 'を表示')}
											onclick={() => enter(item)}
											><span>{sectionTitle(item)}</span><ChevronRight size={20} /></button
										>
									</h2>
									{#if item.preview}<PreviewViewport section={item}
											>{#snippet children(display)}{@render widget(
													item,
													false,
													display
												)}{/snippet}</PreviewViewport
										>{/if}
								{/if}
							</section>
						{/each}
					{/if}
				</SelectionHost>
			</div>
		</div>{/if}
</div>

{#if newFilter}<FilterSectionDialog
		initial={newFilter}
		onclose={() => (newFilter = null)}
		onsave={createFilter}
	/>{/if}

<style>
	[data-home-feed] :global(.heading h1) {
		margin-block: 0.35rem 0.45rem;
	}
	.source {
		color: var(--muted);
		font-size: 0.85rem;
	}
	.board-action {
		display: inline-flex;
		align-items: center;
		min-height: 44px;
		gap: 0.45rem;
		padding: 0.35rem 0.7rem;
	}

	.detailbar,
	.shelf h2 button {
		display: flex;
		align-items: center;
	}
	.detailbar {
		justify-content: space-between;
		gap: var(--gap);
	}
	.shelf {
		min-width: 0;
		margin-bottom: 1.3rem;
	}
	.shelf h2 {
		margin: 0 0 0.4rem;
	}
	.shelf h2 button {
		justify-content: space-between;
		gap: var(--gap);
		width: 100%;
		min-height: 44px;
		font: inherit;
		text-align: left;
		overflow-wrap: anywhere;
	}
	.shelf h2 :global(svg) {
		color: var(--muted);
	}
	.shortcut {
		margin: 0;
		border-top: 1px solid var(--line);
	}
	.shortcut h2 {
		margin: 0;
	}
	.shortcut h2 button {
		min-height: 54px;
	}
	.shortcut + .shelf:not(.shortcut) {
		margin-top: 1.2rem;
	}
	.detailbar {
		margin-bottom: var(--gap);
	}
	.empty {
		padding: 1.4rem var(--gap);
		background: var(--surface);
		border-radius: var(--radius);
	}
	.empty :global(svg) {
		color: var(--muted);
	}
</style>
