<script lang="ts">
	import { onMount } from 'svelte';
	import { SvelteMap } from 'svelte/reactivity';
	import type { Session } from '../connection';
	import { tr, uiText } from '../i18n';
	import CatalogSample from './CatalogSample.svelte';
	import WeeklyDiscoverArtists from './WeeklyDiscoverArtists.svelte';
	import type { Preview } from '../boards/display';
	import PreviewItem from '../boards/PreviewItem.svelte';
	import { errorMessage, type Album } from './catalog';
	import { artistArtwork } from './artistArtwork';
	import type { DiscoverArtistRef } from './discovery';
	import { observePick, reportPick } from './discoverInteractions';
	import {
		actOnPick,
		answerLabels,
		pickLabels,
		discoverRowKey,
		readWeeklyPage,
		stateArtist,
		setDiscoverSource,
		tuneTaste,
		tuningLabels,
		undoStatement,
		type DiscoverGroup,
		type PickAction,
		type PickRow,
		type WeeklyPage
	} from './weeklyDiscover';

	let {
		id,
		session,
		display,
		onopen,
		onartist,
		expanded = false,
		active = true,
		refreshRevision = 0
	}: {
		id: string;
		session: Session;
		display: Preview;
		onopen: (album: Album) => void;
		onartist: (artist: DiscoverArtistRef) => void;
		expanded?: boolean;
		active?: boolean;
		refreshRevision?: number;
	} = $props();
	let page = $state.raw<WeeklyPage>();
	let further = $state<WeeklyPage>();
	let readError = $state('');
	let actionError = $state('');
	let pageError = $state('');
	let saving = $state(false);
	let sampleKey = $state('');
	let loadingMore = $state(false);
	let revision = $state(0);
	let owner: AbortController | undefined;
	let lastRefresh: number | undefined;
	let lastId: string | undefined, lastSession: Session | undefined;
	const emptyLabels: Record<string, string> = {
		'discover-weekly_set': 'No weekly picks yet.',
		'discover-later': 'No albums saved for later.',
		'discover-past_weeks': 'No past weeks yet.',
		'discover-taste': 'Your listening history has no taste groups yet.',
		'discover-told': 'No Discover feedback yet.'
	};
	const answers = ['know_it', 'not_now', 'not_artist', 'no'] as const;
	const tunings = ['more_from_seed', 'less_from_seed', 'phase'] as const;
	const changeEvent = 'otohari-discover-week-changed';
	onMount(() => {
		function changed(event: Event) {
			const changed = (event as CustomEvent<{ serverUrl: string; userId?: string }>).detail;
			if (changed?.serverUrl === session.serverUrl && changed.userId === session.userId) revision++;
		}
		window.addEventListener(changeEvent, changed);
		return () => window.removeEventListener(changeEvent, changed);
	});
	$effect(() => {
		const section = id,
			account = session;
		const refresh = refreshRevision;
		void revision;
		if (!active) {
			further = undefined;
			return;
		}
		const controller = new AbortController();
		owner = controller;
		readError = pageError = actionError = '';
		loadingMore = false;
		// Feedback refreshes the weekly summary without collapsing the open Dig further list.
		if (section !== lastId || account !== lastSession || refresh !== lastRefresh) {
			further = undefined;
			lastRefresh = refresh;
		}
		if (section !== lastId || account !== lastSession) {
			page = undefined;
			sampleKey = '';
			lastId = section;
			lastSession = account;
		}
		let timer: ReturnType<typeof setTimeout> | undefined;
		let checks = 0;
		async function read() {
			try {
				const data = await readWeeklyPage(account, section, controller.signal);
				if (controller.signal.aborted) return;
				page = data;
				if (data.updating && checks++ < 12)
					timer = setTimeout(() => {
						if (!document.hidden) void read();
					}, 15_000);
			} catch (error) {
				if (!controller.signal.aborted) readError = errorMessage(error);
			}
		}
		void read();
		return () => {
			clearTimeout(timer);
			controller.abort();
		};
	});

	function visible(groups: DiscoverGroup[], limit: number) {
		const result: DiscoverGroup[] = [];
		for (const group of groups) {
			if (limit <= 0) break;
			// On a board put the next unanswered pick first. Opening the section
			// always shows the full set in the order chosen by the server.
			const source =
				!expanded && id === 'discover-weekly_set'
					? [...group.rows].sort(
							(a, b) =>
								Number(b.kind === 'album' && b.pick.state === 'open') -
								Number(a.kind === 'album' && a.pick.state === 'open')
						)
					: group.rows;
			const rows = source.slice(0, limit);
			if (rows.length) result.push({ ...group, rows });
			limit -= rows.length;
		}
		return result;
	}
	async function nextPage(isFurther: boolean) {
		const signal = owner?.signal;
		if (!signal || signal.aborted || loadingMore) return;
		const previous = isFurther ? further : page;
		if (previous && !previous.next) return;
		loadingMore = true;
		pageError = '';
		try {
			const next = await readWeeklyPage(
				session,
				isFurther ? 'more' : id,
				signal,
				previous?.next || undefined
			);
			if (signal.aborted) return;
			const groups = previous?.groups.slice() ?? [];
			for (const group of next.groups) {
				const index = groups.findIndex((g) => g.title === group.title);
				if (index < 0) groups.push(group);
				else {
					const rows = new SvelteMap(groups[index].rows.map((row) => [discoverRowKey(row), row]));
					for (const row of group.rows) rows.set(discoverRowKey(row), row);
					groups[index] = { ...group, rows: [...rows.values()] };
				}
			}
			const updated = { ...next, groups };
			if (isFurther) further = updated;
			else page = updated;
		} catch (error) {
			if (!signal.aborted) pageError = errorMessage(error);
		} finally {
			if (!signal.aborted) loadingMore = false;
		}
	}
	async function write(change: () => Promise<unknown>) {
		if (saving) return false;
		const account = session;
		saving = true;
		actionError = '';
		try {
			await change();
			window.dispatchEvent(
				new CustomEvent(changeEvent, {
					detail: { serverUrl: account.serverUrl, userId: account.userId }
				})
			);
			return true;
		} catch (error) {
			if (session === account) actionError = errorMessage(error);
			return false;
		} finally {
			saving = false;
		}
	}
	function answer(pick: PickRow, action: PickAction, more: boolean) {
		const origin = more ? 'dig_further' : id === 'discover-later' ? 'later' : 'weekly_set';
		void write(async () => {
			const state = await actOnPick(session, pick, action, origin);
			if (more) {
				pick.state = state;
				if (action === 'keep') pick.album.requested = true;
			}
		});
	}
</script>

{#snippet tune(target: number | string)}
	{#each tunings as kind (kind)}
		<button
			type="button"
			class="text-button"
			disabled={saving}
			onclick={() => write(() => tuneTaste(session, kind, target))}
			>{uiText(tuningLabels[kind])}</button
		>
	{/each}
{/snippet}

{#snippet renderGroups(groups: DiscoverGroup[], more = false)}
	{#each visible(groups, display.limit) as group (group.tasteNumber ?? group.title)}
		{#if group.title}<h3>
				{more || id === 'discover-told' ? uiText(group.title) : group.title}
			</h3>{/if}
		{#if expanded && group.tasteNumber !== undefined}
			{@const target = group.tasteNumber}
			<details>
				<summary aria-label={uiText('Tune this group') + ' · ' + group.title}
					>{uiText('Tune this group')}</summary
				>
				<div class="actions">{@render tune(target)}</div>
			</details>
		{/if}
		<div class="preview-items">
			{#each group.rows as row (discoverRowKey(row))}
				{#if row.kind === 'album'}
					{@const pick = row.pick}
					{@const album = pick.album}
					{@const status = pick.state ? uiText(pickLabels[pick.state]) : ''}
					<PreviewItem
						{session}
						title={album.title}
						subtitle={album.artist}
						artwork={album.art}
						coverSeed={album.group || album.localId || album.title}
						libraryBadge={pick.inLibrary}
						detail={[status, pick.reason].filter(Boolean).join(' · ')}
						onclick={album.group || album.localId
							? () => {
									if (id === 'discover-weekly_set') void reportPick(session, album.group, 'opened');
									onopen(album);
								}
							: undefined}
						observe={observePick(session, album.group, active && id === 'discover-weekly_set')}
					>
						{#snippet actions()}
							{#if !pick.inLibrary && album.artist && album.title}
								<CatalogSample {session} card={{ album, reason: pick.reason ?? '', artistId: pick.artistId }} {active} library={false} />
							{/if}
							{#if expanded && album.group && id !== 'discover-past_weeks'}
								<details
									ontoggle={(event) => {
										const key = (more ? 'more:' : 'week:') + discoverRowKey(row);
										if (event.currentTarget.open) sampleKey = key;
										else if (sampleKey === key) sampleKey = '';
									}}
								>
									<summary aria-label={uiText('Actions') + ' · ' + album.title}
										>{uiText('Actions')}</summary
									>
									<div class="actions">
										{#if pick.inLibrary && sampleKey === (more ? 'more:' : 'week:') + discoverRowKey(row)}
											<CatalogSample
												{session}
												card={{ album, reason: pick.reason ?? '', artistId: pick.artistId }}
												{active}
											/>
										{/if}
										{#if !pick.inLibrary && !album.requested && (pick.state === 'open' || pick.state === 'later' || !pick.state)}
											<button
												type="button"
												class="text-button"
												disabled={saving}
												onclick={() => answer(pick, 'keep', more)}>{uiText('Request album')}</button
											>
										{/if}
										{#if pick.state === 'later'}
											<button
												type="button"
												class="text-button"
												disabled={saving}
												onclick={() => answer(pick, 'remove', more)}
												>{uiText('Remove from Later')}</button
											>
										{:else}
											<button
												type="button"
												class="text-button"
												disabled={saving}
												onclick={() => answer(pick, 'later', more)}
												>{uiText('Save for later')}</button
											>
										{/if}
										{#each answers as action (action)}
											{#if action !== 'not_artist' || pick.artistId}
												<button
													type="button"
													class="text-button"
													disabled={saving}
													onclick={() => answer(pick, action, more)}
													>{uiText(answerLabels[action])}</button
												>
											{/if}
										{/each}
									</div>
								</details>
							{/if}
						{/snippet}
					</PreviewItem>
				{:else if row.kind === 'artist'}
					{@const artist = row.artist}
					{@const art = artistArtwork(artist.id, undefined)}
					<PreviewItem
						{session}
						title={artist.name}
						coverSeed={artist.id}
						artwork={art.art}
						fallbackArt={art.fallbackArt}
						onclick={() => onartist(artist)}
					>
						{#snippet actions()}{#if expanded}
								<details>
									<summary aria-label={uiText('Tune artist') + ' · ' + artist.name}
										>{uiText('Tune artist')}</summary
									>
									<div class="actions">
										{@render tune(artist.id)}
										<button
											type="button"
											class="text-button"
											disabled={saving}
											onclick={() => write(() => stateArtist(session, artist))}
											>{uiText('Add to artists you love')}</button
										>
									</div>
								</details>
							{/if}{/snippet}
					</PreviewItem>
				{:else}
					{@const title =
						row.kind === 'stated'
							? row.artist.artist_name
							: row.kind === 'tuning'
								? row.entry.group_label || row.entry.name || row.entry.target
								: (row.entry.target === 'artist'
										? row.entry.artist_name
										: row.entry.release_name) || row.entry.artist_name}
					<PreviewItem {session} {title}>
						{#snippet actions()}{#if expanded}
								<button
									type="button"
									class="text-button"
									disabled={saving}
									aria-label={uiText('Undo') + ' · ' + title}
									onclick={() => write(() => undoStatement(session, row))}>{uiText('Undo')}</button
								>
							{/if}{/snippet}
					</PreviewItem>
				{/if}
			{/each}
		</div>
	{/each}
{/snippet}

{#if readError}
	<p role="alert">{readError}</p>
	<button class="secondary" onclick={() => revision++}>{uiText('Retry')}</button>
{/if}
{#if !page}
	{#if !readError}<p class="muted" role="status">{uiText('Loading…')}</p>{/if}
{:else}
	{#if page.note}<p class="muted">{uiText(page.note)}</p>{/if}
	{#if page.shortLine}<p class="muted">{page.shortLine}</p>{/if}
	{#if expanded && (id === 'discover-taste' || id === 'discover-told' || (id === 'discover-weekly_set' && !page.week?.total))}
		<WeeklyDiscoverArtists
			{session}
			{active}
			{saving}
			onadd={(artist) => write(() => stateArtist(session, artist))}
		/>
	{/if}
	{#if expanded && page.offSources}
		<fieldset>
			<legend>{uiText('Recommendation sources')}</legend>
			{#each page.sources ?? [] as source (source)}
				<label
					><input
						type="checkbox"
						role="switch"
						checked={!page.offSources.includes(source)}
						disabled={saving}
						onchange={(event) => {
							const enabled = event.currentTarget.checked;
							event.currentTarget.checked = !enabled;
							void write(() =>
								setDiscoverSource(session, source, enabled)
							);
						}}
					/>{source === 'lastfm' ? 'Last.fm' : 'ListenBrainz'}</label
				>
			{/each}
		</fieldset>
	{/if}
	{#if page.week && page.week.total}
		<p class="muted">
			{page.week.answered}/{page.week.total}
			{tr('answered', '回答済み')} · {tr('Next set', '次のセット')}
			{page.week.nextSet}
		</p>
	{/if}
	{@render renderGroups(page.groups)}
	{#if !page.note && !page.groups.some((g) => g.rows.length)}
		<p class="muted">{uiText(emptyLabels[id])}</p>
	{/if}
	{#if expanded && page.next}
		<button class="secondary" disabled={loadingMore} onclick={() => nextPage(false)}
			>{uiText('Load more')}</button
		>
	{/if}
	{#if expanded && id === 'discover-weekly_set'}
		{#if further}
			{@render renderGroups(further.groups, true)}
			{#if !further.groups.some((g) => g.rows.length)}<p class="muted">
					{uiText('No further picks yet.')}
				</p>{/if}
		{/if}
		{#if !further || further.next}
			<button class="secondary" disabled={loadingMore} onclick={() => nextPage(true)}
				>{uiText(further ? 'More picks' : 'Dig further')}</button
			>
		{/if}
	{/if}
{/if}
{#if actionError || pageError}<p role="alert">{actionError || pageError}</p>{/if}

<style>
	h3 {
		font-size: 1rem;
		margin: 0.6rem 0 0.25rem;
	}
	details {
		min-width: 0;
	}
	summary {
		color: var(--accent);
		cursor: pointer;
		padding: 0.35rem 0.2rem;
		font-size: 0.88rem;
	}
	.actions {
		display: flex;
		flex-wrap: wrap;
		gap: 0.2rem 0.6rem;
	}
</style>
