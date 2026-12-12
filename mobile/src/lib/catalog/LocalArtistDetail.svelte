<script lang="ts" module>
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	type ArtistView = components['schemas']['ArtistView'];
	export type LocalArtist = Pick<ArtistView, 'id' | 'name'> &
		Partial<
			Pick<
				ArtistView,
				| 'favorite'
				| 'artist_mbid'
				| 'album_count'
				| 'track_count'
				| 'appearance_track_count'
				| 'disambiguation'
			>
		>;
</script>

<script lang="ts">
	import { tr, uiText } from '../i18n';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import ArtistHeader from './ArtistHeader.svelte';
	import { prepareLibraryPlayback } from '../player/libraryWindow';
	import { beginPlaybackPreparation } from './browseActions';
	import { getJson, type Session } from '../connection';
	import { errorMessage, path, type Album, type OnPlay } from './catalog';
	import { addArtist, createShelf, type DiscoverArtistRef } from './discovery';
	import Favorite from './Favorite.svelte';
	import SelectionHost from './SelectionHost.svelte';
	import Library from './Library.svelte';
	import OwnedArtistAlbums from './OwnedArtistAlbums.svelte';
	import { ArrowLeft, Disc3, ListMusic, Play, Search, Shuffle } from '@lucide/svelte';
	import { artistProfile } from './artistProfile.svelte';
	import ArtistOverview from './ArtistOverview.svelte';
	import ArtistAppearanceTracks from './ArtistAppearanceTracks.svelte';
	import ArtistPersonalTracks from './ArtistPersonalTracks.svelte';
	import PreviewItem from '../boards/PreviewItem.svelte';
	let {
		session,
		artist,
		active,
		onopen,
		onartist,
		ondiscover,
		onsearch,
		onplay,
		onback,
		backLabel = 'Back to artists'
	}: {
		session: Session;
		artist: LocalArtist;
		active: boolean;
		onopen: (a: Album) => void;
		onartist: (a: LocalArtist) => void;
		ondiscover: (a: DiscoverArtistRef, list?: readonly DiscoverArtistRef[]) => void;
		onsearch?: (name: string) => void;
		onplay: OnPlay;
		onback: () => void;
		backLabel?: string;
	} = $props();
	let view = $state<'overview' | 'songs' | 'appearances'>('overview'),
		summary = $state<ArtistView | null>(null),
		error = $state(''),
		retry = $state(0);
	const current = $derived(summary ?? artist);
	const profile = artistProfile(() => ({
		session,
		mbid: current.artist_mbid,
		disambiguation: current.disambiguation
	}));
	const libraryStats = $derived(
		[
			current.album_count == null
				? ''
				: current.album_count.toLocaleString() +
					' ' +
					uiText(current.album_count === 1 ? 'album' : 'albums'),
			current.track_count == null
				? ''
				: current.track_count.toLocaleString() +
					' ' +
					uiText(current.track_count === 1 ? 'track' : 'tracks')
		]
			.filter(Boolean)
			.join(' · ')
	);
	let similar = $state.raw<ReturnType<typeof createShelf>['artists']>([]);
	$effect(() => {
		const account = session;
		const mbid = current.artist_mbid;
		similar = [];
		if (!mbid) return;
		const job = new AbortController();
		void getJson<components['schemas']['SimilarArtistsResponse']>(
			account,
			path('/api/v3/artists/{artist_mbid}/similar', { artist_mbid: mbid }, { count: 6 }),
			job.signal
		)
			.then((response) => {
				if (job.signal.aborted) return;
				const shelf = createShelf('');
				for (const row of response.similar_artists ?? []) {
					if (row.musicbrainz_id !== mbid && row.local_id !== current.id) addArtist(shelf, row);
				}
				similar = shelf.artists;
			})
			.catch(() => {});
		return () => job.abort();
	});
	function openCatalog() {
		if (current.artist_mbid)
			ondiscover({
				id: current.artist_mbid,
				name: current.name,
				localId: current.id,
				disambiguation: current.disambiguation
			});
		else onsearch?.(current.name);
	}
	let releaseType = $state<'all' | 'album' | 'ep' | 'single' | 'compilation' | 'other' | 'unknown'>(
		'all'
	);
	$effect(() => {
		const account = session,
			chosen = artist;
		void retry;
		let valid = true;
		summary = null;
		error = '';
		// Library lists already supply the summary. Search can open an artist using only a local ID and name.
		if (chosen.favorite === undefined && chosen.album_count === undefined)
			void getJson<ArtistView>(
				account,
				path('/api/v3/library/artists/{id}', { id: chosen.id })
			).then(
				(row) => {
					if (valid) summary = row;
				},
				(cause) => {
					if (valid) error = errorMessage(cause);
				}
			);
		return () => {
			valid = false;
		};
	});

	let playRequest = $state.raw<AbortController>(),
		playError = $state('');
	$effect(() => {
		void session;
		void artist;
		void active;
		void view;
		playError = '';
		return () => {
			playRequest?.abort();
		};
	});
	async function play(shuffle: boolean) {
		if (playRequest) return;
		const job = new AbortController();
		playRequest = job;
		playError = '';
		const finish = beginPlaybackPreparation(() => job.abort());
		try {
			const batch = await prepareLibraryPlayback(
				session,
				{ artist_id: artist.id, sort: shuffle ? 'random' : 'album', order: 'asc' },
				job.signal
			);
			if (job.signal.aborted) return;
			finish();
			await onplay(batch.tracks, 0, batch.continuation);
		} catch (cause) {
			if (!job.signal.aborted) playError = errorMessage(cause);
		} finally {
			finish();
			if (playRequest === job) playRequest = undefined;
		}
	}
</script>

<section data-part="local-artist-detail">
	<ArtistHeader
		{session}
		localId={current.id}
		mbid={current.artist_mbid}
		name={current.name}
		{onback}
		{backLabel}
		{onplay}
	>
		{#snippet overview()}
			<ArtistOverview
				name={current.name}
				identity={profile.identity}
				biography={profile.biography}
				summary={libraryStats}
			/>
		{/snippet}
		{#snippet actions()}
			{#if view === 'overview'}
				<button class="primary" disabled={!!playRequest} onclick={() => play(false)}>
					<Play size={17} aria-hidden="true" />{uiText('Play all')}
				</button>
				<button class="secondary" disabled={!!playRequest} onclick={() => play(true)}>
					<Shuffle size={17} aria-hidden="true" />{uiText('Shuffle all')}
				</button>
			{/if}
			{#if current.favorite !== undefined}<Favorite
					{session}
					kind="artist"
					id={current.id}
					value={current.favorite}
				/>{/if}
		{/snippet}
		{#snippet moreActions(close)}
			<button
				disabled={!!playRequest}
				onclick={() => {
					close();
					void play(false);
				}}
			>
				<Play size={17} aria-hidden="true" />{uiText('Play all')}
			</button>
			<button
				disabled={!!playRequest}
				onclick={() => {
					close();
					void play(true);
				}}
			>
				<Shuffle size={17} aria-hidden="true" />{uiText('Shuffle all')}
			</button>
			<button
				onclick={() => {
					close();
					view = 'songs';
				}}
			>
				<ListMusic size={17} aria-hidden="true" />{uiText('All songs')}
			</button>
			<button
				onclick={() => {
					close();
					view = 'appearances';
				}}
			>
				<Disc3 size={17} aria-hidden="true" />{uiText('Appears on')}
			</button>
			{#if current.artist_mbid || onsearch}
				<button
					onclick={() => {
						close();
						openCatalog();
					}}
				>
					<Search size={17} aria-hidden="true" />{tr(
						'Search artist catalog',
						'アーティストのカタログを検索'
					)}
				</button>
			{/if}
		{/snippet}
	</ArtistHeader>
	{#if playError}<p role="alert">{playError}</p>{/if}
	{#if error}<p role="alert">{error}</p>
		<button class="text-button" onclick={() => retry++}>{uiText('Reload artist profile')}</button>
	{/if}
	<div hidden={view !== 'overview'}>
		<section class="artist-section" aria-label={uiText('Library')}>
			<div class="release-heading">
				<h2>{uiText('Library')}</h2>
				<div class="release-options">
					<InlineChoice selected={releaseType} label={tr('Release type', 'リリースの種類')}>
						<select bind:value={releaseType}>
							<option value="all">{tr('All releases', 'すべてのリリース')}</option>
							<option value="album">{tr('Albums', 'アルバム')}</option>
							<option value="ep">{tr('EPs', 'EP')}</option>
							<option value="single">{tr('Singles', 'シングル')}</option>
							<option value="compilation">{tr('Compilations', 'コンピレーション')}</option>
							<option value="other">{tr('Other releases', 'その他のリリース')}</option>
							<option value="unknown">{tr('Unknown', '不明')}</option>
						</select>
					</InlineChoice>
				</div>
			</div>
			<SelectionHost {session} {onplay} active={active && view === 'overview'} scope={releaseType}>
				{#if releaseType === 'all'}
					<Library
						{session}
						artist={current}
						kind="albums"
						active={active && view === 'overview'}
						{onopen}
						{onartist}
						{onplay}
					/>
				{:else}
					<OwnedArtistAlbums
						{session}
						artistId={artist.id}
						artistMbid={current.artist_mbid}
						kind={releaseType}
						active={active && view === 'overview'}
						{onopen}
					/>
				{/if}
			</SelectionHost>
			{#if current.appearance_track_count !== 0}
				<ArtistAppearanceTracks
					{session}
					artistId={artist.id}
					active={active && view === 'overview'}
					{onplay}
				/>
			{/if}
		</section>
		<div class="artist-section">
			<ArtistPersonalTracks
				{session}
				artistId={artist.id}
				active={active && view === 'overview'}
				{onplay}
			/>
		</div>
		{#if similar.length}
			<section class="artist-section" aria-label={tr('Similar artists', '似ているアーティスト')}>
				<h2>{tr('Similar artists', '似ているアーティスト')}</h2>
				<div class="related-artists">
					{#each similar as item (item.target?.id ?? item.name)}
						{@const target = item.target}
						<PreviewItem
							{session}
							title={item.name}
							artwork={item.art}
							fallbackArt={item.fallbackArt}
							coverSeed={target?.id ?? item.name}
							onclick={target
								? () =>
										ondiscover(
											target,
											similar.flatMap((row) => row.target ?? [])
										)
								: undefined}
						/>
					{/each}
				</div>
			</section>
		{/if}
		{#if profile.tags.length}
			<section class="artist-section" aria-label={tr('Genres', 'ジャンル')}>
				<h2>{tr('Genres', 'ジャンル')}</h2>
				<ul class="genres">
					{#each profile.tags as tag (tag)}<li>{tag}</li>{/each}
				</ul>
			</section>
		{/if}
	</div>
	{#if view !== 'overview'}
		<section class="artist-section">
			<button class="text-button back-overview" onclick={() => (view = 'overview')}>
				<ArrowLeft size={17} aria-hidden="true" />{tr(
					'Back to artist overview',
					'アーティストの概要に戻る'
				)}
			</button>
			<h2>{uiText(view === 'songs' ? 'All songs' : 'Appears on')}</h2>
			{#key view}
				<SelectionHost {session} {onplay} {active} scope={view}>
					<Library
						{active}
						{session}
						artist={current}
						kind={view === 'songs' ? 'songs' : 'albums'}
						artistAppearances={view === 'appearances'}
						{onopen}
						{onartist}
						{onplay}
					/>
				</SelectionHost>
			{/key}
		</section>
	{/if}
</section>

<style>
	.artist-section {
		min-width: 0;
		border-top: 1px solid var(--line);
		padding-top: 0.7rem;
		margin-block: 1rem;
	}
	[data-part='local-artist-detail'] .artist-section > h2 {
		margin: 0 0 0.4rem;
		font-size: 1.15rem;
	}
	.release-heading,
	.release-options {
		display: flex;
		align-items: center;
		flex-wrap: wrap;
		gap: 0.4rem;
	}
	.release-heading {
		justify-content: space-between;
		margin-bottom: 0.55rem;
	}
	.release-heading h2 {
		margin: 0;
	}
	.release-options {
		min-width: 0;
	}
	.release-options :global(.inline-choice) {
		max-width: 100%;
		min-width: 0;
	}
	.release-options button {
		display: grid;
		place-items: center;
		width: 44px;
		min-height: 44px;
	}
	.genres {
		display: flex;
		flex-wrap: wrap;
		gap: 0.35rem;
		padding: 0;
		list-style: none;
	}
	.genres li {
		max-width: 100%;
		overflow-wrap: anywhere;
		padding: 0.2rem 0.65rem;
		border: 1px solid var(--line);
		border-radius: 1rem;
		background: var(--surface);
		color: var(--muted);
	}
	.related-artists {
		--preview-art: 2.75rem;
		--preview-height: 3.55rem;
		--preview-padding: 0.3rem;
		--preview-gap: 0.65rem;
	}
	.related-artists :global(.art) {
		border-radius: 50%;
		overflow: hidden;
	}
	.back-overview {
		display: inline-flex;
		align-items: center;
		gap: 0.4rem;
		min-height: 44px;
	}
</style>
