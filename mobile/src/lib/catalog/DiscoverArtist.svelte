<script lang="ts">
	import { uiText, tr } from '../i18n';
	import { tick } from 'svelte';

	import InlineChoice from '../controls/InlineChoice.svelte';

	import { UserRoundPlus, UserRoundCheck } from '@lucide/svelte';
	import ArtistHeader from './ArtistHeader.svelte';
	import { getJson, type Session } from '../connection';
	import {
		artistReleases,
		follow,
		followStatus,
		type DiscoverArtistRef,
		type ReleaseType
	} from './discovery';
	import { errorMessage, path, type Album, type OnPlay } from './catalog';
	import ArtistChart from './ArtistChart.svelte';
	import { loadNearEnd } from './browseViewport';
	import SelectionHost from './SelectionHost.svelte';
	import Albums from './Albums.svelte';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';

	let {
		session,
		artist,
		onopen,
		onplay,
		onback,
		library = false,
		active = true
	}: {
		session: Session;
		artist: DiscoverArtistRef;
		onopen: (a: Album) => void;
		onplay: OnPlay;
		onback: () => void;
		library?: boolean;
		active?: boolean;
	} = $props();
	let view = $state<'releases' | 'albums' | 'songs'>('releases');
	let filters: HTMLDivElement;
	async function showTopAlbums() {
		view = 'albums';
		await tick();
		filters?.querySelector<HTMLButtonElement>('[role="combobox"]')?.focus();
	}
	let profile = $state<components['schemas']['ArtistInfo']>();
	let biography = $state('');
	let biographyExpanded = $state(false);
	const biographyTeaser = $derived(
		biography.length > 220
			? biography.slice(0, 220).replace(/\s+\S*$/, '').trimEnd() + '…'
			: biography
	);
	function regionName(code: string | null | undefined) {
		if (!code || !/^[A-Z]{2}$/.test(code)) return;
		return typeof Intl.DisplayNames === 'function'
			? new Intl.DisplayNames(document.documentElement.lang || undefined, {
					type: 'region',
					fallback: 'code'
				}).of(code)
			: code;
	}
	const identity = $derived.by(() => {
		const description = profile?.disambiguation?.trim() || artist.disambiguation?.trim();
		const kind = profile?.type || artist.typeInfo;
		const label =
			kind === 'Group' ? tr('Band', 'バンド') : kind === 'Person' ? uiText('Artist') : kind;
		const begin = profile?.life_span?.begin?.match(/^\d{4}/)?.[0];
		const end = profile?.life_span?.end?.match(/^\d{4}/)?.[0];
		const years = begin && end ? `${begin}–${end}` : undefined;
		return [description, label, regionName(profile?.country), years].filter(Boolean).join(' · ');
	});
	const tags = $derived(
		[...new Set(profile?.tags?.map((tag) => tag.trim()).filter(Boolean))].slice(0, 3)
	);
	$effect(() => {
		const account = session;
		const target = artist;
		profile = undefined;
		biography = '';
		biographyExpanded = false;
		if (target.localOnly) return;
		const request = new AbortController();
		const { signal } = request;
		const params = { artist_mbid: target.id };
		// Optional information must never delay the release list or surface provider outages there.
		void getJson<components['schemas']['ArtistInfo']>(
			account,
			path('/api/v3/artists/{artist_mbid}', params),
			signal
		)
			.then((info) => {
				if (!signal.aborted) profile = info;
			})
			.catch(() => {});
		void getJson<components['schemas']['ArtistExtendedInfo']>(
			account,
			path('/api/v3/artists/{artist_mbid}/extended', params),
			signal
		)
			.then((info) => {
				if (!signal.aborted) biography = info.description?.trim() ?? '';
			})
			.catch(() => {});
		return () => request.abort();
	});
	let releaseType = $state<ReleaseType>('all');
	let pageRequest: AbortController | undefined;
	let refresh = $state(0),
		followRefresh = $state(0),
		albums = $state<Album[]>([]),
		releaseError = $state('');
	let next = $state<number | null>(),
		cursor = $state<string | null>(),
		warming = $state(false),
		busy = $state(true),
		adding = $state(false);
	let status = $state<Awaited<ReturnType<typeof followStatus>> | null>(null),
		followError = $state(''),
		saving = $state(false);
	let generation = 0;
	$effect(() => {
		const account = session,
			target = artist,
			type = releaseType;
		const request = new AbortController();
		void refresh;
		let current = true;
		generation++;
		albums = [];
		next = cursor = undefined;
		warming = false;
		busy = true;
		adding = false;
		releaseError = '';
		void artistReleases(account, target, 0, undefined, type, request.signal)
			.then(
				(page) => {
					if (!current) return;
					albums = page.albums;
					next = page.next;
					cursor = page.cursor;
					warming = page.warming;
				},
				(cause) => {
					if (current) releaseError = errorMessage(cause);
				}
			)
			.finally(() => {
				if (current) busy = false;
			});
		return () => {
			current = false;
			request.abort();
			pageRequest?.abort();
			generation++;
		};
	});
	async function more() {
		if (adding || busy) return;
		const owner = generation;
		pageRequest = new AbortController();
		adding = true;
		releaseError = '';
		try {
			const page = await artistReleases(
				session,
				artist,
				next ?? 0,
				cursor ?? undefined,
				releaseType,
				pageRequest.signal
			);
			if (owner !== generation) return;
			const ids = new Set(albums.map((a) => a.localId || a.group));
			albums = [...albums, ...page.albums.filter((a) => !ids.has(a.localId || a.group))];
			next = page.next;
			cursor = page.cursor;
			warming = page.warming;
		} catch (cause) {
			if (owner === generation) releaseError = errorMessage(cause);
		} finally {
			if (owner === generation) adding = false;
		}
	}
	$effect(() => {
		const account = session,
			target = artist;
		void followRefresh;
		let current = true;
		status = null;
		followError = '';
		saving = false;
		if (!target.localOnly)
			void followStatus(account, target.id).then(
				(v) => {
					if (current) status = v;
				},
				(cause) => {
					if (current) followError = errorMessage(cause);
				}
			);
		return () => {
			current = false;
		};
	});
	async function toggle() {
		if (!status || saving) return;
		const account = session,
			target = artist;
		saving = true;
		followError = '';
		try {
			const changed = await follow(account, target.id, !status.followed);
			if (account === session && target.id === artist.id) status = changed;
		} catch (cause) {
			if (account === session && target.id === artist.id) followError = errorMessage(cause);
		} finally {
			if (account === session && target.id === artist.id) saving = false;
		}
	}
</script>

<section data-part="artist-detail">
	<ArtistHeader
		{session}
		name={artist.name}
		subtitle={identity}
		localId={artist.localOnly ? artist.id : artist.localId}
		mbid={artist.localOnly ? undefined : artist.id}
		backLabel="Back"
		{onback}
		{onplay}
		radioFirst
	>
		{#snippet actions()}
			{#if status}<button
					class="icon-button"
					disabled={saving}
					aria-pressed={status.followed}
					aria-label={uiText(status.followed ? 'Unfollow artist' : 'Follow artist')}
					title={uiText(status.followed ? 'Unfollow artist' : 'Follow artist')}
					onclick={toggle}
					>{#if status.followed}<UserRoundCheck size={19} />{:else}<UserRoundPlus
							size={19}
						/>{/if}</button
				>{/if}
		{/snippet}
	</ArtistHeader>
	{#if tags.length || biography}
		<div class="artist-overview">
			{#if tags.length}
				<ul aria-label={tr('Artist tags', 'アーティストのタグ')}>
					{#each tags as tag (tag)}<li>{tag}</li>{/each}
				</ul>
			{/if}
			{#if biography}
				<p>{biographyExpanded ? biography : biographyTeaser}</p>
				{#if biographyTeaser !== biography}
					<button
						class="text-button"
						aria-expanded={biographyExpanded}
						onclick={() => (biographyExpanded = !biographyExpanded)}
					>
						{biographyExpanded ? tr('Show less', '閉じる') : tr('Read more', '続きを読む')}
					</button>
				{/if}
			{/if}
		</div>
	{/if}
	{#if followError}<p role="alert">{followError}</p>
		{#if !status}<button class="secondary" onclick={() => followRefresh++}
				>{uiText('Reload follow status')}</button
			>{/if}{/if}
	{#if !artist.localOnly && view === 'releases'}
		<ArtistChart {session} {artist} {active} {onopen} {onplay} view="albums" onviewall={showTopAlbums} />
	{/if}
	<div class="artist-filters" bind:this={filters}>
		{#if !artist.localOnly}<InlineChoice selected={view} label={uiText('Artist view')}
				><select bind:value={view}
					><option value="releases">{uiText('Releases')}</option><option value="albums"
						>{uiText('Top albums')}</option
					><option value="songs">{uiText('Top songs')}</option></select
				></InlineChoice
			>{/if}
		{#if !artist.localOnly && view === 'releases'}
			<InlineChoice selected={releaseType} label={tr('Release type', 'リリースの種類')}
				><select bind:value={releaseType}>
					<option value="all">{tr('All releases', 'すべてのリリース')}</option>
					<option value="albums">{tr('Albums', 'アルバム')}</option>
					<option value="eps">{tr('EPs', 'EP')}</option>
					<option value="singles">{tr('Singles', 'シングル')}</option>
				</select></InlineChoice
			>
		{/if}
	</div>
	<SelectionHost
		{session}
		{onplay}
		{active}
		enabled={library}
		scope={artist.id + view + releaseType}
	>
		{#if view !== 'releases' && !artist.localOnly}<ArtistChart
				{active}
				{session}
				{artist}
				{view}
				{onopen}
				{onplay}
			/>{:else if busy}<p role="status">{uiText('Loading releases…')}</p>
		{:else}
			{#if albums.length}<Albums
					{active}
					{session}
					{albums}
					{onopen}
				/>{:else if !releaseError && !warming}<p>{uiText('No releases found.')}</p>{/if}
			{#if releaseError}<p role="alert">{releaseError}</p>
				{#if !albums.length}<button class="secondary" onclick={() => refresh++}
						>{uiText('Try again')}</button
					>{/if}{/if}
			{#if next != null || cursor}<button
					class="secondary"
					data-selection-more={(library && !releaseError) || undefined}
					use:loadNearEnd={{ active, enabled: library && !adding && !releaseError, load: more }}
					disabled={adding}
					onclick={more}>{adding ? uiText('Loading…') : uiText('More releases')}</button
				>{/if}
			{#if warming}<p role="status">{uiText('DroppedNeedle is loading the artist’s catalog.')}</p>
				<button class="secondary" onclick={() => refresh++}>{uiText('Refresh releases')}</button
				>{/if}
		{/if}
	</SelectionHost>
</section>

<style>
	.artist-overview {
		margin-block: 0.8rem 1rem;
		color: var(--muted);
		font-size: 0.94rem;
		overflow-wrap: anywhere;
	}
	.artist-overview p {
		max-width: 62ch;
		margin: 0.5rem 0 0;
		white-space: pre-line;
	}
	.artist-overview ul {
		display: flex;
		flex-wrap: wrap;
		gap: 0.35rem;
		list-style: none;
		padding: 0;
		margin: 0;
	}
	.artist-overview li {
		max-width: 100%;
		padding: 0.12rem 0.55rem;
		border: 1px solid var(--line);
		border-radius: 1rem;
		background: var(--surface);
		font-size: 0.8rem;
	}
	.artist-overview .text-button {
		min-height: 44px;
	}
	.artist-filters {
		display: flex;
		align-items: center;
		flex-wrap: wrap;
		gap: 0.25rem;
	}
	.artist-filters {
		margin-bottom: 0.4rem;
	}
</style>
