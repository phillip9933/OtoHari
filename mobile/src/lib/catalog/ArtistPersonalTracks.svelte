<script lang="ts">
	import { SvelteSet } from 'svelte/reactivity';
	import { Heart, Star } from '@lucide/svelte';
	import { untrack } from 'svelte';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { getJson, type Session } from '../connection';
	import { tr, uiText } from '../i18n';
	import { feedbackScope, libraryFeedbackChanged } from '../offline/feedbackStore';
	import { errorMessage, localSong, path, type OnPlay } from './catalog';
	import TrackList from './TrackList.svelte';
	import { trackRatings } from './trackRatings.svelte';
	import { readArtistTrackView, saveArtistTrackView, type ArtistTrackView } from './browsePreferences';

	let {
		session,
		artistId,
		active,
		onplay
	}: { session: Session; artistId: string; active: boolean; onplay: OnPlay } = $props();
	let view = $state(untrack(() => readArtistTrackView(session)));
	let tracks = $state.raw<ReturnType<typeof localSong>[]>([]);
	let busy = $state(true),
		error = $state(''),
		next = $state<string>(),
		revision = $state(0);
	let loadMore: (() => void) | undefined;
	const ids = $derived(tracks.map((track) => track.id));
	const ratingFor = trackRatings(
		() => session,
		() => ids,
		() => active && view === 'rated'
	);

	function chooseView(value: ArtistTrackView) {
		view = value;
		saveArtistTrackView(session, value);
	}

	$effect(() => {
		if (active) view = readArtistTrackView(session);
	});

	$effect(() => {
		const account = session;
		const id = artistId;
		const rated = view === 'rated';
		void revision;
		const job = new AbortController();
		const cursors = new SvelteSet<string>();
		const seen = new SvelteSet<string>();
		tracks = [];
		next = undefined;

		async function load(after?: string) {
			busy = true;
			error = '';
			try {
				const page = await getJson<components['schemas']['TrackListPage']>(
					account,
					path(
						'/api/v3/library/tracks',
						{},
						{
							artist_id: id,
							favorites: rated ? undefined : 'true',
							rating: rated ? 1 : undefined,
							rating_mode: rated ? 'at_least' : undefined,
							sort: 'title',
							order: 'asc',
							limit: 24,
							after
						}
					),
					job.signal
				);
				if (job.signal.aborted) return;
				const added = [];
				for (const row of page.items) {
					if (seen.has(row.id)) continue;
					added.push(localSong(row));
					seen.add(row.id);
				}
				tracks = [...tracks, ...added];
				next = page.next && !cursors.has(page.next) ? page.next : undefined;
				if (next) cursors.add(next);
			} catch (cause) {
				if (!job.signal.aborted) error = errorMessage(cause);
			} finally {
				if (!job.signal.aborted) busy = false;
			}
		}

		const refresh = (event: Event) => {
			if ((event as CustomEvent<string>).detail === feedbackScope(account)) revision++;
		};
		window.addEventListener(libraryFeedbackChanged, refresh);
		loadMore = () => {
			if (!busy) void load(next);
		};
		void load();
		return () => {
			job.abort();
			window.removeEventListener(libraryFeedbackChanged, refresh);
			loadMore = undefined;
		};
	});
</script>

<section aria-label={tr('Your tracks', 'あなたの曲')} class="personal">
	<div class="heading">
		<h2>{tr('Your tracks', 'あなたの曲')}</h2>
		<div class="choices" role="group" aria-label={tr('Track collection', '曲のコレクション')}>
			<button aria-pressed={view === 'favorites'} onclick={() => chooseView('favorites')}>
				<Heart size={15} aria-hidden="true" />{uiText('Favorites')}
			</button>
			<button aria-pressed={view === 'rated'} onclick={() => chooseView('rated')}>
				<Star size={15} aria-hidden="true" />{tr('Rated', '評価済み')}
			</button>
		</div>
	</div>
	{#if tracks.length}<TrackList
			{session}
			{tracks}
			{onplay}
			ratingFor={view === 'rated' ? ratingFor : undefined}
		/>{/if}
	{#if error}
		<p role="alert">{error}</p>
		<button class="secondary" onclick={() => loadMore?.()}>{uiText('Try again')}</button>
	{:else if busy}
		<p role="status">{uiText('Loading…')}</p>
	{:else if next}
		<button class="secondary" onclick={() => loadMore?.()}>{uiText('More tracks')}</button>
	{:else if !tracks.length}
		<p class="empty">
			{view === 'favorites'
				? tr(
						'You haven’t favorited any tracks by this artist.',
						'このアーティストのお気に入りの曲はまだありません。'
					)
				: tr(
						'You haven’t rated any tracks by this artist.',
						'このアーティストの曲はまだ評価されていません。'
					)}
		</p>
	{/if}
</section>

<style>
	.heading {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 0.5rem;
		flex-wrap: wrap;
	}
	h2 {
		margin: 0;
	}
	.choices {
		display: flex;
		flex-wrap: wrap;
		gap: 0.2rem;
		padding: 0.18rem;
		border: 1px solid var(--line);
		border-radius: var(--radius);
		background: var(--surface);
	}
	.choices button {
		display: inline-flex;
		align-items: center;
		justify-content: center;
		gap: 0.32rem;
		padding: 0 0.55rem;
		min-height: 44px;
		font-size: 0.84rem;
		border-radius: calc(var(--radius) - 0.16rem);
	}
	.choices button[aria-pressed='true'] {
		background: var(--accent);
		color: var(--on-accent);
	}
	.personal :global([data-part="track-list"] > .row:last-child > button:first-child) {
		border-bottom: 0;
	}
	.empty {
		color: var(--muted);
	}
</style>
