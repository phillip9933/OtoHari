<script lang="ts">
	import { DnError, type Session } from '../connection';
	import { tick, untrack } from 'svelte';
	import { get } from 'svelte/store';
	import {
		Album,
		AudioLines,
		Check,
		ChevronDown,
		Compass,
		ListPlus,
		Play,
		Route,
		UsersRound,
		Waypoints
	} from '@lucide/svelte';
	import { tr, uiText } from '../i18n';
	import Cover from '../catalog/Cover.svelte';
	import { preferredOffline } from '../offline/media';
	import { player, queueOrder, type PlayerTrack } from '../player';
	import { cover, errorMessage } from '../catalog/catalog';
	import { finishSoundMix, previewSoundMix, startSoundMix, stationFor } from '../catalog/byEar';
	import type { MixPattern } from '../catalog/soundMix';

	let { session, track, ondone }: { session: Session; track: PlayerTrack; ondone: () => void } =
		$props();
	const modes = $derived([
		{
			id: 'close',
			icon: AudioLines,
			name: tr('Stay close', '近い音'),
			detail: tr(
				'The closest sounds to your starting song, nearest first.',
				'最初の曲と音が近い順に再生します。'
			)
		},
		{
			id: 'trail',
			icon: Route,
			name: tr('Sound trail', '音をたどる'),
			detail: tr(
				'Change direction every three songs, following the sound of the last one.',
				'3曲ごとに直前の曲を起点にして、似た音をたどります。'
			)
		},
		{
			id: 'artists',
			icon: UsersRound,
			name: tr('Artist rotation', 'アーティスト巡り'),
			detail: tr(
				'Hear a different artist on each turn before returning to the same artist.',
				'似た音を持つアーティストを一組ずつ順に再生します。'
			)
		},
		{
			id: 'albums',
			icon: Album,
			name: uiText('Album tour'),
			detail: uiText('Hear a different album with each pick.')
		},
		{
			id: 'detour',
			icon: Waypoints,
			name: uiText('Artist detour'),
			detail: uiText('Find similar sounds from artists other than the starting artist.')
		},
		{
			id: 'contrast',
			icon: Compass,
			name: uiText('Near and far'),
			detail: uiText('Alternate the closest matches with songs further down the list.')
		}
	] as const);
	// Show the running station's mode when this song reopens its picker.
	const initialMode = untrack(() => {
		const station = get(stationFor(session));
		return station?.seed.track_id === track.id && station.order === queueOrder(get(player))
			? station.pattern
			: undefined;
	});
	let pattern = $state<MixPattern>(initialMode ?? 'close'),
		retry = $state(0);
	let tracks = $state.raw<PlayerTrack[]>([]),
		issue = $state(''),
		loading = $state(true),
		busy = $state(false);
	const store = $derived(stationFor(session));
	const seedId = $derived(track.id),
		seedArtist = $derived(track.artist),
		albumId = $derived(track.albumId),
		album = $derived(track.album),
		albumArtist = $derived(track.albumArtist);
	const active = $derived(modes.find((item) => item.id === pattern)!);
	const modeList = $props.id();
	let choosing = $state(false),
		cacheOnly = $state(true);
	let trigger: HTMLButtonElement;
	function choose(mode: MixPattern) {
		pattern = mode;
		choosing = false;
		tick().then(() => trigger?.focus({ preventScroll: true }));
	}
	const seedArt = $derived(
		track.artworkUrl?.startsWith(session.serverUrl + '/')
			? track.artworkUrl.slice(session.serverUrl.length)
			: track.artworkUrl
	);

	const extending = $derived(!!$store?.pattern && $store.order === queueOrder($player));

	$effect(() => {
		const account = session,
			seed = { id: seedId, artist: seedArtist, albumId, album, albumArtist },
			mode = pattern;
		void retry;
		const request = new AbortController();
		loading = true;
		issue = '';
		tracks = [];
		async function load() {
			try {
				const offline = !navigator.onLine || (await preferredOffline(account));
				if (request.signal.aborted) return;
				cacheOnly = offline;
				if (offline)
					throw Error(
						tr('Go online to find sound matches.', '似た音の曲を探すにはオンラインにしてください。')
					);
				const result = await previewSoundMix(account, mode, seed, [], request.signal);
				if (!request.signal.aborted) tracks = result;
			} catch (error) {
				if (request.signal.aborted) return;
				issue =
					error instanceof DnError && error.code === 'SOUND_ANALYSIS_OFF'
						? tr('Sound analysis is off in DroppedNeedle.', 'DroppedNeedleの音響解析はオフです。')
						: error instanceof DnError && error.status === 404
							? tr(
									'No sound analysis available for this song on this server.',
									'このサーバーでは、この曲の音響解析を利用できません。'
								)
							: errorMessage(error);
			} finally {
				if (!request.signal.aborted) loading = false;
			}
		}
		void load();
		return () => request.abort();
	});

	async function play(next: boolean) {
		if (busy || loading || !tracks.length) return;
		busy = true;
		issue = '';
		try {
			if (next) {
				const queued = new Set($player.tracks.map((song) => song.id));
				const fresh = [track, ...tracks].filter((song) => !queued.has(song.id));
				if (!fresh.length)
					throw Error(
						tr('These songs are already in the queue.', 'これらの曲はすでにキューにあります。')
					);
				await player.enqueue(fresh, session, 'next');
			} else await startSoundMix(session, pattern, track, tracks);
			ondone();
		} catch (error) {
			issue = errorMessage(error);
		} finally {
			busy = false;
		}
	}
</script>

<div class="radio-picker">
	<header class="seed">
		<div class="seed-art">
			<Cover
				{session}
				path={seedArt}
				fallback={cover(track.releaseGroupMbid, track.albumId)}
				seed={track.album || track.id}
				{cacheOnly}
			/>
		</div>
		<div class="metadata">
			<small>{uiText('Starting track')}</small><strong>{track.title}</strong>{#if track.artist}<span
					>{track.artist}</span
				>{/if}
		</div>
	</header>

	<div class="mode-picker">
		<button
			class="mode-trigger"
			bind:this={trigger}
			aria-expanded={choosing}
			aria-controls={modeList}
			disabled={busy}
			onclick={() => (choosing = !choosing)}
		>
			<active.icon aria-hidden="true" />
			<span><small>{uiText('Radio mode')}</small><strong>{active.name}</strong></span>
			<ChevronDown size={18} class="chevron" aria-hidden="true" />
		</button>
		<div
			class="mode-list"
			id={modeList}
			hidden={!choosing}
			role="group"
			aria-label={uiText('Radio mode')}
		>
			{#each modes as mode (mode.id)}
				<button
					class="mode-option"
					aria-label={mode.name}
					aria-pressed={mode.id === pattern}
					disabled={busy}
					onclick={() => choose(mode.id)}
				>
					<mode.icon size={20} aria-hidden="true" /><span
						><strong>{mode.name}</strong><small>{mode.detail}</small></span
					>
					{#if mode.id === pattern}<Check size={18} aria-hidden="true" />{/if}
				</button>
			{/each}
		</div>
		{#if !choosing}<p class="mode-detail">{active.detail}</p>{/if}
	</div>

	{#if loading}<p role="status">{tr('Finding sound matches…', '似た音の曲を検索中…')}</p>
	{:else if tracks.length}
		<div class="actions">
			<button class="primary" disabled={busy} onclick={() => play(false)}
				><Play size={18} />{uiText('Start radio queue')}</button
			>
			{#if $player.tracks.length}<button
					class="secondary"
					disabled={busy}
					onclick={() => play(true)}><ListPlus size={18} />{uiText('Add next')}</button
				>{/if}
		</div>
		<p class="hint">
			{tr(
				'A new queue starts with this song and finds more matches while the app is open.',
				'新しいキューはこの曲から始まり、アプリを開いている間は似た曲が追加されます。'
			)}
		</p>
	{:else if !issue}<p role="status">
			{tr(
				'No analysed tracks sound close to this one yet.',
				'解析済みの曲に似ている曲はまだありません。'
			)}
		</p>{/if}
	{#if issue}<p role="alert">{issue}</p>{/if}
	{#if !loading && !tracks.length}<button class="text-button" onclick={() => retry++}
			>{tr('Retry', '再試行')}</button
		>{/if}
	{#if extending}<button class="text-button" disabled={busy} onclick={() => finishSoundMix(session)}
			>{uiText('Stop adding songs')}</button
		>{/if}
	{#if tracks.length}
		<section class="preview">
			<h3>{uiText('Coming up')} <span>{tracks.length}</span></h3>
			<ol aria-label={uiText('Coming up')}>
				{#each tracks as song (song.id)}
					<li>
						<div class="song-art">
							<Cover {session} path={song.artworkUrl} seed={song.album || song.id} {cacheOnly} />
						</div>
						<div class="metadata"><strong>{song.title}</strong><small>{song.artist}</small></div>
					</li>
				{/each}
			</ol>
		</section>
	{/if}
</div>

<style>
	.radio-picker {
		display: grid;
		gap: 0.9rem;
		min-width: 0;
	}
	p,
	h3,
	ol {
		margin: 0;
	}
	.seed {
		display: flex;
		align-items: center;
		gap: 0.85rem;
	}
	.seed-art {
		width: 3.75rem;
		flex: none;
	}
	.metadata,
	.mode-trigger span,
	.mode-option span {
		display: grid;
		min-width: 0;
		gap: 0.15rem;
	}
	.seed strong {
		font-size: 1.12rem;
	}
	.metadata strong,
	.metadata span,
	.metadata small {
		overflow-wrap: anywhere;
	}
	small,
	.metadata span,
	.hint,
	.mode-detail,
	h3 span {
		color: var(--muted);
	}
	.mode-picker {
		border-block: 1px solid var(--line);
	}
	.mode-trigger,
	.mode-option {
		width: 100%;
		display: grid;
		grid-template-columns: 1.5rem minmax(0, 1fr) 1.2rem;
		align-items: center;
		gap: 0.8rem;
		min-height: 48px;
		text-align: start;
		padding: 0.7rem 0.35rem;
		background: none;
		box-shadow: none;
		border: 0;
		color: var(--text);
		font: inherit;
	}
	.mode-trigger :global(svg:first-child),
	.mode-option[aria-pressed='true'] :global(svg) {
		color: var(--accent);
	}
	.mode-trigger[aria-expanded='true'] :global(.chevron) {
		transform: rotate(180deg);
	}
	.mode-trigger strong {
		font-size: 1rem;
	}
	.mode-option[aria-pressed='true'] {
		background: color-mix(in srgb, var(--accent) 9%, transparent);
		border-radius: var(--radius);
	}
	.mode-option small,
	.mode-detail,
	.hint {
		font-size: 0.88rem;
		line-height: 1.35;
	}
	.mode-detail {
		padding: 0 0.35rem 0.7rem;
	}
	.mode-list {
		padding-block-end: 0.4rem;
	}
	.actions {
		display: flex;
		flex-wrap: wrap;
		align-items: stretch;
		gap: 0.5rem;
	}
	.actions button {
		display: flex;
		justify-content: center;
		align-items: center;
		gap: 0.45rem;
		min-height: 44px;
		flex: 1 1 8rem;
		overflow-wrap: anywhere;
	}
	.actions :global(svg) {
		flex: none;
	}
	.text-button {
		justify-self: start;
		min-height: 44px;
	}
	.preview h3 {
		display: flex;
		align-items: baseline;
		justify-content: space-between;
		font-size: 1rem;
		padding-block: 0.4rem;
	}
	h3 span {
		font-weight: 400;
		font-size: 0.88rem;
		font-variant-numeric: tabular-nums;
	}
	ol {
		list-style: none;
		padding: 0;
	}
	li {
		display: flex;
		align-items: center;
		gap: 0.75rem;
		padding: 0.45rem 0;
		border-block-start: 1px solid var(--line);
		min-height: 46px;
	}
	.song-art {
		width: 2.5rem;
		flex: none;
	}
</style>
