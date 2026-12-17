<script lang="ts">
	import { SvelteMap } from 'svelte/reactivity';
	import { accountTheme } from '../appearance/accountTheme';
	import { editionSongs } from './editionSongs';
	import { albumFlames } from './albumFlames.svelte';
	import { trackRatings } from './trackRatings.svelte';
	import TrackFlameLegend from './TrackFlameLegend.svelte';
	import TrackFlame from './TrackFlame.svelte';
	import AlbumSamples from './AlbumSamples.svelte';
	import CatalogSample from './CatalogSample.svelte';
	import { tr, uiText } from '../i18n';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import WebDetail from './WebDetail.svelte';
	import { onMount } from 'svelte';
	import { ArrowDown, ArrowUp, Check, CloudDownload, Disc3, Filter, Play, Shuffle, Star } from '@lucide/svelte';
	import { shuffled } from '../player/shuffle';
	import { albumCopies, type CopyPicker } from './albumCopies';
	import { getJson, type Session } from '../connection';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import AlbumInfo from './AlbumInfo.svelte';
	import type { LocalArtist } from './LocalArtistDetail.svelte';
	import type { PlayerTrack } from '../player';
	import {
		albumTracks,
		editions,
		editionLabel,
		editionTracks,
		errorMessage,
		path,
		requestAlbum,
		type Album,
		type Edition,
		type OnPlay
	} from './catalog';
	import LibraryRadio from './LibraryRadio.svelte';
	import HomePinButton from './HomePinButton.svelte';
	import { albumPin } from './homePins';
	import RequestSong from './RequestSong.svelte';
	import { playBuild } from '../distribution';
	import TrackActions from './TrackActions.svelte';
	import Favorite from './Favorite.svelte';
	import AlbumHero from './AlbumHero.svelte';
	import SelectionHost from './SelectionHost.svelte';
	import TrackList from './TrackList.svelte';
	import { trackDuration } from './TrackRow.svelte';
	import { trackChoice } from './librarySelection.svelte';
	import { detailInventory } from './detailInventory.svelte';
	import DetailAvailability from './DetailAvailability.svelte';
	import AppliedFilters from './AppliedFilters.svelte';
	import { availabilityLabels, matchesAvailability, type Availability } from '../offline/library';
	import { offlineSupported } from '../offline/media';
	let {
		album,
		session,
		onplay,
		onback,
		oncopy,
		onartist,
		onrequests,
		foreground = true,
		backLabel = 'Back'
	}: {
		album: Album;
		session: Session;
		onplay: OnPlay;
		onback: () => void;
		oncopy: (album: Album) => void;
		onartist: (artist: LocalArtist) => void;
		onrequests: () => void;
		backLabel?: string;
		foreground?: boolean;
	} = $props();
	let tracks = $state<PlayerTrack[]>([]),
		choices = $state<Edition[]>([]),
		selected = $state('');
	let busy = $state(true),
		loadingEditions = $state(false),
		sending = $state(false);
	let error = $state(''),
		editionsError = $state(''),
		requestError = $state(''),
		receipt = $state('');
	let showEditions = $state(false);
	const editionId = $props.id();
	let listed = $state<Awaited<ReturnType<typeof editionTracks>> | null>(null),
		listError = $state(''),
		listBusy = $state(false);
	const groupId = $derived(album.group || tracks[0]?.releaseGroupMbid);
	const songs = $derived(listed ? editionSongs(listed, tracks) : []);
	const flameMode = $derived(
		$accountTheme?.session.userId === session.userId &&
		$accountTheme?.session.serverUrl === session.serverUrl
			? $accountTheme?.appearance?.track_popularity_flames
			: undefined
	);
	const libraryFlames = albumFlames(
		() => session,
		() => tracks.map((track) => track.recordingMbid),
		() => flameMode,
		() => foreground && !busy && !error
	);
	const editionFlames = albumFlames(
		() => session,
		() => listed?.tracks.map((track) => track.recording_id) ?? [],
		() => flameMode,
		() => foreground && !listBusy && (!tracks.length || showEditions)
	);
	type Schema = components['schemas'];
	let notes = $state.raw<Schema['LastFmAlbumEnrichment']>();
	let resolvedArtist = $state.raw<LocalArtist>();
	const artistId = $derived(
		album.artistId ||
		tracks.find((track) => track.albumArtistId)?.albumArtistId ||
		tracks.find((track) => track.artistId && track.artist === album.artist)?.artistId
	);
	const artistLink = $derived(artistId ? { id: artistId, name: album.artist } : resolvedArtist);
	const details = $derived(notes?.summary?.trim());
	const genres = $derived.by(() => {
		const tags = new SvelteMap<string, string>();
		for (const value of [...tracks.map((track) => track.genre), ...(notes?.tags?.map((tag) => tag.name) ?? [])]) {
			const genre = value?.trim();
			if (genre && !tags.has(genre.toLowerCase())) tags.set(genre.toLowerCase(), genre);
		}
		return [...tags.values()];
	});
	$effect(() => {
		const account = session;
		const group = album.group;
		const localId = album.localId;
		const credit = album.artist;
		const job = new AbortController();
		const { signal } = job;
		notes = undefined;
		resolvedArtist = undefined;
		if (group)
			void getJson<Schema['LastFmAlbumEnrichment']>(account, path('/api/v3/albums/{album_id}/lastfm', { album_id: group }), signal)
				.then((result) => { if (!signal.aborted) notes = result; })
				.catch(() => {});
		if (!localId && group && credit) {
			void (async () => {
				const info = await getJson<Schema['AlbumBasicInfo']>(account, path('/api/v3/albums/{album_id}/basic', { album_id: group }), signal);
				const mbid = info.artist_id?.toLowerCase();
				if (!mbid || signal.aborted) return;
				const result = await getJson<Schema['ArtistPage']>(account, path('/api/v3/library/artists', {}, { q: info.artist_name || credit, limit: 50 }), signal);
				if (signal.aborted) return;
				const artist = result.items.find((row) => row.artist_mbid?.toLowerCase() === mbid);
				if (artist) resolvedArtist = artist;
			})().catch(() => {});
		}
		return () => job.abort();
	});
	let active = true;
	let read: AbortController | undefined;
	let copies = $state.raw<CopyPicker>();
	const device = detailInventory(
		() => session,
		() => foreground && !!tracks.length
	);
	const ratingPreference = 'dn.mobile.album.show-ratings';
	let showRatings = $state(localStorage.getItem(ratingPreference) === 'true');
	const trackIds = $derived(tracks.map((track) => track.id));
	const ratingFor = trackRatings(
		() => session,
		() => trackIds,
		() => showRatings && foreground && !busy && !error,
		device
	);
	function toggleRatings() {
		showRatings = !showRatings;
		localStorage.setItem(ratingPreference, String(showRatings));
	}
	let availability = $state<Availability>('all');
	let filterOpen = $state(false),
		descending = $state(false),
		shuffling = $state(false),
		shuffleError = $state('');
	let albumMenu = $state<TrackActions>();
	const multipleDiscs = $derived(new Set(tracks.map((t) => t.discNumber || 1)).size > 1);
	const downloaded = $derived(
		tracks.length > 0 &&
			tracks.every((t) => device.inventory?.byId.get(t.id)?.origin === 'downloaded')
	);
	async function shuffleAlbum() {
		if (shuffling || !shown.length) return;
		shuffling = true;
		shuffleError = '';
		try {
			const songs = await shuffled(shown, session);
			if (active && foreground) await onplay(songs, 0);
		} catch (e) {
			if (active) shuffleError = errorMessage(e);
		} finally {
			if (active) shuffling = false;
		}
	}
	const rows = $derived(
		tracks
			.map((track, index) => ({ track, position: index + 1 }))
			.filter(
				({ track }) =>
					availability === 'all' ||
					(device.inventory && matchesAvailability(device.inventory, track.id, availability))
			)
	);
	const ordered = $derived(descending ? [...rows].reverse() : rows);
	const editionRows = $derived(tracks.length && descending ? [...songs].reverse() : songs);
	const shown = $derived(ordered.map((r) => r.track));
	const choicesInView = $derived(shown.map((track) => trackChoice(track)));
	const eligible = $derived(new Set(choicesInView.map((c) => c.id)));
	const countOnDevice = $derived(
		tracks.reduce((n, t) => n + Number(!!device.inventory?.byId.has(t.id)), 0)
	);
	export function getPlaybackAvailability() {
		return availability === 'all' ? undefined : availability;
	}
	async function loadChoices() {
		if (!groupId || loadingEditions) return;
		loadingEditions = true;
		editionsError = '';
		try {
			const answer = await editions(session, groupId, read?.signal);
			if (!active) return;
			choices = answer.items;
			selected =
				answer.items.find((e) => e.release_mbid === (album.release ?? answer.selected_release_mbid))
					?.release_mbid ?? '';
		} catch (e) {
			if (active) editionsError = errorMessage(e);
		} finally {
			if (active) loadingEditions = false;
		}
	}
	async function readCopies(found: PlayerTrack[], signal: AbortSignal) {
		try {
			const result = await albumCopies(session, album, found, signal);
			if (!signal.aborted) copies = result;
		} catch {
			// Optional copy metadata must not prevent playback or the edition picker.
		}
	}
	async function load() {
		read?.abort();
		const request = new AbortController();
		read = request;
		busy = true;
		error = '';
		copies = undefined;
		try {
			const found = await albumTracks(session, album, request.signal);
			if (request.signal.aborted) return;
			tracks = found;
			if (found.length) {
				void readCopies(found, request.signal);
			} else {
				await readCopies(found, request.signal);
				if (!request.signal.aborted && !copies && !album.imported)
					await loadChoices();
			}
		} catch (e) {
			if (!request.signal.aborted) error = errorMessage(e);
		} finally {
			if (!request.signal.aborted) busy = false;
		}
	}

	async function submit() {
		if (sending || receipt || busy) return;
		sending = true;
		requestError = '';
		try {
			const reply = await requestAlbum(session, album, selected || null);
			if (active) receipt = reply.message || 'Request received.';
		} catch (e) {
			if (active) requestError = errorMessage(e);
		} finally {
			if (active) sending = false;
		}
	}
	onMount(() => {
		void load();
		return () => {
			active = false;
			read?.abort();
		};
	});
	$effect(() => {
		const group = groupId;
		const fallback = tracks.length ? album.release : choices[0]?.release_mbid;
		const id = selected || (tracks.length && showEditions ? undefined : fallback);
		const account = session;
		listed = null;
		listError = '';
		listBusy = false;
		if (!group || (!id && !tracks.length)) return;
		listBusy = true;
		const request = new AbortController();
		void editionTracks(account, group, id || undefined, request.signal)
			.then(
				(rows) => {
					if (!request.signal.aborted && Array.isArray(rows?.tracks)) listed = rows;
				},
				(e) => {
					if (!request.signal.aborted) listError = errorMessage(e);
				}
			)
			.finally(() => {
				if (!request.signal.aborted) listBusy = false;
			});
		return () => request.abort();
	});
</script>

{#snippet extraActions(close: () => void)}
	<HomePinButton
		{session}
		pin={albumPin(album)}
		compact
		ondone={close}
		labels={{
			add: tr('Pin album to Home', 'アルバムをホームにピン留め'),
			remove: tr('Unpin album from Home', 'ホームからアルバムを外す')
		}}
	/>
	{#if album.group}
		<LibraryRadio
			{session}
			seedType="album"
			seedId={album.group}
			seedTitle={album.title}
			label={tr('Play album radio', 'アルバムラジオを再生')}
			onstart={close}
			{onplay}
		/>
		{#if tracks.length}<button
				onclick={() => {
					showEditions = true;
					close();
					if (!choices.length) void loadChoices();
					requestAnimationFrame(() =>
						document.getElementById(editionId)?.scrollIntoView({ block: 'center' })
					);
				}}><Disc3 size={18} aria-hidden="true" />{uiText('Browse editions')}</button
			>{/if}
	{/if}
	{#if album.localId}<WebDetail
			{session}
			route={'/library/albums/' + encodeURIComponent(album.localId)}
			label={uiText('Open album in web app')}
			onopen={close}
		/>
	{:else if album.group}<WebDetail
			{session}
			route={'/album/' + encodeURIComponent(album.group)}
			label={uiText('Open album in web app')}
			onopen={close}
		/>{/if}
{/snippet}
<AlbumHero {session} {album} {tracks} {backLabel} {onback} onartist={artistLink ? () => { if (artistLink) onartist(artistLink); } : undefined}>
	{#snippet actions()}
		<TrackActions
			bind:this={albumMenu}
			{session}
			tracks={shown}
			collection={extraActions}
			label={uiText('Album actions')}
			albumActions
			vertical
		/>
		{#if tracks.length}
			<button
				class="icon-button"
				disabled={shuffling || !shown.length}
				aria-label={tr('Shuffle album', 'アルバムをシャッフル')}
				title={uiText('Shuffle')}
				onclick={shuffleAlbum}><Shuffle size={19} /></button
			>
			<button
				class="primary"
				disabled={!shown.length}
				aria-label={uiText('Play album')}
				onclick={() => onplay(shown, 0)}><Play size={19} />{uiText('Play')}</button
			>
		{/if}
		{#if album.localId && album.favorite !== undefined}<Favorite
				{session}
				kind="album"
				id={album.localId}
				value={album.favorite}
			/>{/if}
		{#if tracks.length && offlineSupported && session.userId}
			<button
				class="icon-button"
				disabled={downloaded}
				aria-label={downloaded
					? tr('Album downloaded', 'ダウンロード済みアルバム')
					: tr('Download album', 'アルバムをダウンロード')}
				title={downloaded ? uiText('Downloaded') : tr('Download album', 'アルバムをダウンロード')}
				onclick={() => albumMenu?.downloadFromAlbum(tracks)}
			>
				{#if downloaded}<Check size={20} />{:else}<CloudDownload size={20} />{/if}
			</button>
		{/if}
	{/snippet}
	{#if copies}
		{@const picker = copies}
		<label class="library-copy">
			{tr('Library copy', 'ライブラリのコピー')}
			<InlineChoice selected={picker.current}>
				<select
					value={picker.current}
					onchange={(event) => {
						const next = picker.items.find((copy) => copy.id === event.currentTarget.value);
						if (next) oncopy(next.album);
					}}
				>
					<option value={picker.current}>{picker.label}</option>
					{#each picker.items as copy (copy.id)}
						<option value={copy.id}>{copy.label}</option>
					{/each}
				</select>
			</InlineChoice>
		</label>
	{/if}
	{#if error}<p role="alert">{error}</p>
		<button class="secondary" onclick={load}>{uiText('Try again')}</button>
	{:else if busy}<p role="status">{uiText('Loading album…')}</p>
	{:else if tracks.length}
		{#if shuffleError}<p role="alert">{shuffleError}</p>{/if}
		<div class="track-tools">
			<button
				class="order"
				aria-label={descending
					? tr('Track number, descending', 'トラック番号、降順')
					: tr('Track number, ascending', 'トラック番号、昇順')}
				onclick={() => (descending = !descending)}
			>
				{tr('Track number', 'トラック番号')}{#if descending}<ArrowUp size={17} />{:else}<ArrowDown
						size={17}
					/>{/if}
			</button>
			<span>{shown.length.toLocaleString()} {uiText(shown.length === 1 ? 'track' : 'tracks')}</span>
			<button
				class="rating-toggle"
				class:active={showRatings}
				aria-pressed={showRatings}
				aria-label={tr('Show track ratings', '曲の評価を表示')}
				title={tr('Show track ratings', '曲の評価を表示')}
				onclick={toggleRatings}
			>
				<Star size={17} fill={showRatings ? 'currentColor' : 'none'} aria-hidden="true" />
				<span>{tr('Ratings', '評価')}</span>
			</button>
			{#if offlineSupported && session.userId}<button
					class="filter"
					aria-expanded={filterOpen}
					class:active={availability !== 'all'}
					aria-label={tr('Filter album tracks', 'アルバムの曲を絞り込み')}
					onclick={() => (filterOpen = !filterOpen)}><Filter size={17} /></button
				>{/if}
		</div>
		{#if libraryFlames.tiers}<TrackFlameLegend mode={flameMode} />{/if}
		<AppliedFilters
			labels={availability === 'all' ? [] : [uiText(availabilityLabels[availability])]}
		/>
		{#if filterOpen}
			<DetailAvailability
				source={device}
				available={countOnDevice}
				total={tracks.length}
				value={availability}
				onchange={(v) => (availability = v)}
			/>
		{/if}

		<SelectionHost
			{session}
			{onplay}
			active={foreground}
			scope={availability}
			choices={() => choicesInView}
			contains={(id) => eligible.has(id)}
		>
			<TrackList
				{session}
				tracks={shown}
				popularity={libraryFlames.tiers}
				positions={ordered.map((r) => r.track.trackNumber || r.position)}
				showDiscs={multipleDiscs}
				{device}
				ratingFor={showRatings ? ratingFor : undefined}
				{onplay}
				albumSheet
				albumArtist={album.artist}
			/>
		</SelectionHost>
		{#if !shown.length && device.inventory}<p>
				{uiText('No tracks match this availability.')}
			</p>{/if}
	{:else if copies}
		<p>
			{tr(
				'This copy has no playable tracks. Choose another library copy above.',
				'このコピーには再生できる曲がありません。上の一覧から別のコピーを選んでください。'
			)}
		</p>
	{:else if album.imported}
		<p>{uiText('This requested copy has no playable files in the library.')}</p>
		<button class="secondary" onclick={load}>{uiText('Refresh album')}</button>
	{:else if !playBuild && (receipt || album.requested)}
		<p role="status">{receipt || uiText('This album has been requested.')}</p>
		<button class="primary" onclick={onrequests}>{uiText('View requests')}</button>
	{:else if playBuild || !album.group}<p>{uiText('This album has no playable tracks.')}</p>{/if}
	{#if groupId && !busy && !error && (tracks.length || (!copies && !album.imported))}
		{#if !tracks.length || (showEditions && availability === 'all')}
			{#if editionsError}<p role="alert">{uiText('Editions could not be loaded.')} {editionsError}</p>
				<button class="secondary" disabled={loadingEditions || sending} onclick={loadChoices}
					>{uiText('Reload editions')}</button
				>{/if}
			<label id={editionId}
				>{uiText('Edition')}
				<InlineChoice {selected}
					><select bind:value={selected} disabled={sending || loadingEditions}>
						<option value="">{uiText('Server preference')}</option>
						{#each choices as edition (edition.release_mbid)}<option value={edition.release_mbid}
								>{editionLabel(edition)}</option
							>{/each}
					</select></InlineChoice
				>
			</label>
			{#if !tracks.length && !album.requested && !receipt && !playBuild}<button
					class="primary"
					disabled={sending || loadingEditions}
					onclick={submit}>{sending ? uiText('Requesting…') : uiText('Request album')}</button
				>{/if}
			{#if requestError}<p role="alert">{requestError}</p>{/if}
			{#if listBusy}<p role="status">{uiText('Loading track list…')}</p>
			{:else if listError}<p role="alert">{listError}</p>
			{:else if tracks.length && listed && !songs.length}
				<p>{tr('No missing songs on this edition.', 'このエディションに不足している曲はありません。')}</p>
			{/if}
		{/if}
		{#if listed && editionRows.length}
			{#if availability === 'all'}
				<h2>{tracks.length ? tr('Missing songs', '不足している曲') : uiText('Tracks')}</h2>
				{#if editionFlames.tiers}<TrackFlameLegend mode={flameMode} />{/if}
			{/if}
			<!-- Keep request receipts when the listener filters the playable files. -->
			<ol hidden={availability !== 'all'}>
				{#each editionRows as t (t)}
					{@const tier = t.recording_id ? editionFlames.tiers?.[t.recording_id.toLowerCase()] : undefined}
					<li class:with-flames={!!editionFlames.tiers}>
						{#if editionFlames.tiers}<TrackFlame {tier} />{/if}
						<span class="edition-index">{t.disc_number > 1 ? t.disc_number + '.' : ''}{t.position}</span>
						<div class="edition-track">
							<span>{t.title}</span>
							{#if t.length}<small>{trackDuration(t.length / 1000)}</small>{/if}
						</div>
						<div class="edition-actions">
							{#if album.artist}
								<CatalogSample
									{session}
									active={foreground && availability === 'all'}
									compact
									song={{ title: t.title, artist: album.artist }}
								/>
							{/if}
							{#if !album.requested && !receipt && !playBuild && t.recording_id}<RequestSong
									{session}
									song={{
										recording_mbid: t.recording_id,
										track_title: t.title,
										artist_name: album.artist,
										album_title: album.title,
										release_group_mbid: groupId,
										release_mbid: listed.selected_release_mbid,
										duration_seconds: t.length == null ? null : Math.round(t.length / 1000)
									}}
								/>{/if}
						</div>
					</li>{/each}
			</ol>
		{/if}
	{/if}
	{#if !busy && !error && !tracks.length && !copies && !listBusy && album.artist && !listed?.tracks.length}
		<AlbumSamples {session} {album} active={foreground}/>
	{/if}
	<AlbumInfo title={album.title} {details} {genres} />
</AlbumHero>

<style>
	.library-copy {
		display: grid;
		gap: 0.35rem;
		margin-block: 0.6rem 1rem;
	}

	.track-tools {
		display: flex;
		align-items: center;
		flex-wrap: wrap;
		gap: 0.35rem;
		min-height: 44px;
		color: var(--album-secondary);
	}
	.order,
	.rating-toggle,
	.filter {
		min-height: 44px;
		display: inline-flex;
		align-items: center;
		justify-content: center;
		gap: 0.35rem;
		color: var(--text);
	}
	.order {
		margin-right: auto;
		font-size: 0.88rem;
	}
	.track-tools span {
		font-size: 0.85rem;
		font-variant-numeric: tabular-nums;
	}
	.rating-toggle,
	.filter {
		min-width: 44px;
	}
	.rating-toggle.active,
	.filter.active {
		color: var(--accent);
	}

	label {
		display: grid;
		grid-template-columns: minmax(0, 1fr);
		gap: 0.45rem;
		margin-block: 1rem;
	}
	select {
		width: 100%;
		min-width: 0;
		padding: 0.7rem;
		background: var(--surface);
		color: var(--text);
		border: 1px solid var(--line);
		border-radius: var(--radius);
		font: inherit;
	}
	ol {
		list-style: none;
		padding: 0;
		margin: 0;
	}
	li {
		display: grid;
		grid-template-columns: minmax(1.2rem, auto) minmax(0, 1fr) auto;
		align-items: start;
		column-gap: 0.5rem;
		padding-block: 0.52rem;
		border-bottom: 1px solid var(--line);
		overflow-wrap: anywhere;
	}
	li.with-flames {
		grid-template-columns: 16px minmax(1.2rem, auto) minmax(0, 1fr) auto;
	}
	.edition-index,
	.edition-track small {
		color: var(--album-secondary, var(--muted));
		font-size: 0.86rem;
	}
	.edition-index,
	li :global(.flame-slot) {
		display: grid;
		place-items: center;
		block-size: 1.4rem;
	}
	.edition-track {
		display: grid;
		line-height: 1.4rem;
	}
	.edition-track small {
		font-variant-numeric: tabular-nums;
	}
	.edition-actions {
		display: flex;
		align-items: center;
		gap: 0.25rem;
	}
</style>
