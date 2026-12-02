<script lang="ts">
	import { DnError, type Session } from '../connection';
	import { tr } from '../i18n';
	import { preferredOffline } from '../offline/media';
	import { player, queueOrder, type PlayerTrack } from '../player';
	import { errorMessage } from '../catalog/catalog';
	import { finishSoundMix, previewSoundMix, startSoundMix, stationFor } from '../catalog/byEar';
	import type { MixPattern } from '../catalog/soundMix';

	let { session, track, ondone }: { session: Session; track: PlayerTrack; ondone: () => void } =
		$props();
	const modes = $derived([
		{
			id: 'close',
			name: tr('Stay close', '近い音'),
			detail: tr(
				'The closest sounds to your starting song, nearest first.',
				'最初の曲と音が近い順に再生します。'
			)
		},
		{
			id: 'trail',
			name: tr('Sound trail', '音をたどる'),
			detail: tr(
				'Change direction every three songs, following the sound of the last one.',
				'3曲ごとに直前の曲を起点にして、似た音をたどります。'
			)
		},
		{
			id: 'artists',
			name: tr('Artist rotation', 'アーティスト巡り'),
			detail: tr(
				'Hear a different artist on each turn before returning to the same artist.',
				'似た音を持つアーティストを一組ずつ順に再生します。'
			)
		}
	] as const);
	let pattern = $state<MixPattern>('close'),
		retry = $state(0);
	let tracks = $state.raw<PlayerTrack[]>([]),
		issue = $state(''),
		loading = $state(true),
		busy = $state(false);
	const store = $derived(stationFor(session));
	const seedId = $derived(track.id),
		seedArtist = $derived(track.artist);
	const extending = $derived(!!$store?.pattern && $store.order === queueOrder($player));

	$effect(() => {
		const account = session,
			seed = { id: seedId, artist: seedArtist },
			mode = pattern;
		void retry;
		const request = new AbortController();
		loading = true;
		issue = '';
		tracks = [];
		async function load() {
			try {
				if (!navigator.onLine || (await preferredOffline(account)))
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

<div class="mix">
	<strong>{track.title}</strong>
	<div role="group" aria-label={tr('Mix pattern', '選曲パターン')} class="patterns">
		{#each modes as mode (mode.id)}
			<button aria-pressed={pattern === mode.id} disabled={busy} onclick={() => (pattern = mode.id)}
				>{mode.name}</button
			>
		{/each}
	</div>
	<p>{modes.find((mode) => mode.id === pattern)?.detail}</p>
	{#if loading}<p role="status">{tr('Finding sound matches…', '似た音の曲を検索中…')}</p>
	{:else if tracks.length}
		<ol>
			{#each tracks as song (song.id)}<li>
					<strong>{song.title}</strong><small>{song.artist}</small>
				</li>{/each}
		</ol>
		<p>
			{tr(
				'A new queue starts with this song and finds more matches while the app is open.',
				'新しいキューはこの曲から始まり、アプリを開いている間は似た曲が追加されます。'
			)}
		</p>
		<div class="actions">
			<button class="primary" disabled={busy} onclick={() => play(false)}
				>{tr('Start new mix queue', '新しいミックスキューを開始')}</button
			>
			{#if $player.tracks.length}<button
					class="secondary"
					disabled={busy}
					onclick={() => play(true)}>{tr('Queue these songs next', 'これらの曲を次に再生')}</button
				>{/if}
		</div>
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
			>{tr('Stop extending this mix', 'このミックスへの自動追加を停止')}</button
		>{/if}
</div>

<style>
	.mix {
		display: grid;
		gap: 0.75rem;
	}
	.mix p,
	.mix ol {
		margin: 0;
	}
	.patterns,
	.actions {
		display: flex;
		flex-wrap: wrap;
		gap: 0.4rem;
	}
	.patterns button {
		flex: 1 1 auto;
	}
	.patterns button[aria-pressed='true'] {
		background: var(--accent);
		color: var(--on-accent);
	}
	ol {
		padding-inline-start: 2rem;
		max-height: min(32dvh, 14rem);
		overflow-y: auto;
	}
	li {
		padding: 0.25rem;
	}
	small {
		display: block;
		color: var(--muted);
	}
</style>
