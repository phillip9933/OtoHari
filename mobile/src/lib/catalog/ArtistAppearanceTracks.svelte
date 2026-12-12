<script lang="ts">
	import { SvelteSet } from 'svelte/reactivity';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { getJson, type Session } from '../connection';
	import { tr, uiText } from '../i18n';
	import { errorMessage, localSong, path, type OnPlay } from './catalog';
	import SelectionHost from './SelectionHost.svelte';
	import TrackList from './TrackList.svelte';

	type Schema = components['schemas'];
	let {
		session,
		artistId,
		active,
		onplay
	}: { session: Session; artistId: string; active: boolean; onplay: OnPlay } = $props();

	const heading = tr('Tracks on other releases', 'ほかのリリースへの参加曲');
	let tracks = $state.raw<ReturnType<typeof localSong>[]>([]);
	let busy = $state(false);
	let error = $state('');
	let next = $state<string>();
	let loadMore: (() => void) | undefined;

	$effect(() => {
		const account = session;
		const artist = artistId;
		const enabled = active;
		tracks = [];
		next = undefined;
		error = '';
		busy = false;
		if (!enabled) return;
		const job = new AbortController();
		const seen = new SvelteSet<string>();
		const visited = new SvelteSet<string>();

		async function readTracks(album: string) {
			const items: ReturnType<typeof localSong>[] = [];
			const cursors = new SvelteSet<string>();
			let after: string | undefined;
			do {
				const page: Schema['TrackListPage'] = await getJson(
					account,
					path(
						'/api/v3/library/tracks',
						{},
						{
							album_id: album,
							artist_id: artist,
							sort: 'album',
							order: 'asc',
							limit: 50,
							after
						}
					),
					job.signal
				);
				job.signal.throwIfAborted();
				items.push(
					...page.items.filter((row) => row.album_id === album).map((row) => localSong(row))
				);
				after = page.next && !cursors.has(page.next) ? page.next : undefined;
				if (after) cursors.add(after);
			} while (after);
			return items;
		}

		async function load(after?: string) {
			busy = true;
			error = '';
			try {
				const checked = new SvelteSet(visited);
				do {
					if (after) checked.add(after);
					const page: Schema['AlbumPage'] = await getJson(
						account,
						path('/api/v3/library/artists/{id}/appearances', { id: artist }, { limit: 6, after }),
						job.signal
					);
					job.signal.throwIfAborted();
					const groups = await Promise.all(page.items.map((album) => readTracks(album.id)));
					job.signal.throwIfAborted();
					const added = [];
					for (const track of groups.flat()) {
						if (seen.has(track.id)) continue;
						seen.add(track.id);
						added.push(track);
					}
					after = page.next && !checked.has(page.next) ? page.next : undefined;
					if (added.length) {
						tracks = [...tracks, ...added];
						break;
					}
				} while (after);
				checked.forEach((cursor) => visited.add(cursor));
				next = after;
			} catch (cause) {
				if (!job.signal.aborted) error = errorMessage(cause);
			} finally {
				if (!job.signal.aborted) busy = false;
			}
		}

		loadMore = () => {
			if (!busy && next) void load(next);
		};
		void load();
		return () => {
			job.abort();
			loadMore = undefined;
		};
	});
</script>

{#if tracks.length}
	<section aria-label={heading} class="appearances">
		<h3>{heading}</h3>
		<SelectionHost {session} {onplay} {active} scope={artistId}>
			<TrackList {session} {tracks} {onplay} showAlbum />
		</SelectionHost>
		{#if error}<p role="alert">{error}</p>{/if}
		{#if next}
			<button class="secondary" disabled={busy} onclick={() => loadMore?.()}>
				{uiText(busy ? 'Loading…' : error ? 'Try again' : 'More tracks')}
			</button>
		{/if}
	</section>
{/if}

<style>
	.appearances {
		margin-top: 0.85rem;
	}
	h3 {
		margin: 0 0 0.25rem;
		font-size: 1rem;
	}
	.secondary {
		margin-top: 0.5rem;
	}
</style>
