<script lang="ts">
	import { Pause, Play, Radio, Search } from '@lucide/svelte';
	import type { Preview } from '../boards/display';
	import PreviewItem from '../boards/PreviewItem.svelte';
	import { DnError, type Session } from '../connection';
	import { tr } from '../i18n';
	import { player, queueOrder } from '../player';
	import { cover, errorMessage, type OnPlay } from './catalog';
	import {
		findSeeds,
		soundMatches,
		soundMeasures,
		soundSong,
		startSoundStation,
		stationFor,
		steerSoundStation,
		traces,
		type BenchTrack,
		type SoundBench,
		type SoundMatch
	} from './byEar';

	let {
		session,
		bench,
		onplay,
		display,
		active = true,
		refreshRevision = 0
	}: {
		session: Session;
		bench?: SoundBench | null;
		onplay: OnPlay;
		display?: Preview;
		active?: boolean;
		refreshRevision?: number;
	} = $props();

	let chosen = $state.raw<{ account: Session; track: BenchTrack } | null>(null);
	const seed = $derived(chosen?.account === session ? chosen.track : bench?.seed);
	let choosing = $state(false),
		search = $state(''),
		found = $state.raw<BenchTrack[]>([]);
	let searching = $state(false),
		searchError = $state('');
	let matches = $state.raw<SoundMatch[]>([]),
		loading = $state(false),
		issue = $state('');
	let selected = $state(''),
		compare = $state(false),
		paths = $state.raw<string[]>([]),
		plotIssue = $state('');
	let notice = $state(''),
		busy = $state(false),
		retry = $state(0);
	const match = $derived(matches.find((t) => t.track_id === selected) ?? matches[0]);
	const store = $derived(stationFor(session));
	const stationActive = $derived(
		!!$store && !$store.pattern && $store.order === queueOrder($player)
	);
	const current = $derived($player.tracks[$player.index]);
	let command: AbortController | undefined;
	$effect(() => {
		void session;
		return () => command?.abort();
	});

	$effect(() => {
		const account = session,
			text = search.trim();
		found = [];
		searchError = '';
		const enabled = active && choosing && text.length >= 2;
		searching = enabled;
		if (!enabled) return;
		const controller = new AbortController();
		const timer = setTimeout(async () => {
			try {
				const tracks = await findSeeds(account, text, controller.signal);
				if (!controller.signal.aborted) found = tracks;
			} catch (err) {
				if (!controller.signal.aborted) searchError = errorMessage(err);
			} finally {
				if (!controller.signal.aborted) searching = false;
			}
		}, 250);
		return () => {
			clearTimeout(timer);
			controller.abort();
		};
	});

	$effect(() => {
		const account = session,
			id = seed?.track_id;
		void retry;
		void refreshRevision;
		void bench?.analysis_version;
		matches = [];
		issue = '';
		notice = '';
		selected = '';
		compare = false;
		loading = !!(active && id && bench);
		if (!active || !id || !bench) return;
		const controller = new AbortController();
		soundMatches(account, id, controller.signal)
			.then(
				(tracks) => {
					if (!controller.signal.aborted) matches = tracks;
				},
				(err) => {
					if (controller.signal.aborted) return;
					if (err instanceof DnError && err.status === 404)
						issue = tr(
							'DN has no sound analysis for this track yet.',
							'この曲の音響解析はまだありません。'
						);
					else if (err instanceof DnError && err.code === 'SOUND_ANALYSIS_OFF')
						issue = tr(
							'Sound analysis is off in DroppedNeedle.',
							'DroppedNeedleの音響解析はオフです。'
						);
					else issue = errorMessage(err);
				}
			)
			.finally(() => {
				if (!controller.signal.aborted) loading = false;
			});
		return () => controller.abort();
	});

	$effect(() => {
		const account = session,
			a = seed?.track_id,
			b = match?.track_id;
		void refreshRevision;
		void bench?.analysis_version;
		paths = [];
		plotIssue = '';
		if (!active || !compare || !a || !b) return;
		const controller = new AbortController();
		Promise.all([
			soundMeasures(account, a, controller.signal),
			soundMeasures(account, b, controller.signal)
		]).then(
			([first, second]) => {
				if (!controller.signal.aborted) paths = traces(first, second);
			},
			(err) => {
				if (!controller.signal.aborted) plotIssue = errorMessage(err);
			}
		);
		return () => controller.abort();
	});

	function choose(track: BenchTrack) {
		chosen = { account: session, track };
		choosing = false;
		search = '';
	}

	function closeness(track: SoundMatch) {
		if (track.closeness === 'very_close') return tr('Very close', 'とても近い');
		if (track.closeness === 'close') return tr('Close', '近い');
		return tr('A little alike', '少し似ている');
	}

	async function act(action: 'play' | 'radio' | 'more_like' | 'not_this' | 'stop') {
		if (busy) return;
		command = new AbortController();
		const { signal } = command;
		busy = true;
		notice = '';
		try {
			if (action === 'stop' && stationActive) {
				await player.setPlaying(false);
				store.set(null);
			} else if (action === 'play' && match) {
				await onplay(matches.map(soundSong), matches.indexOf(match));
			} else if (action === 'radio' && match) {
				if (!(await startSoundStation(session, match, onplay, signal)))
					notice = tr('No tracks for this station yet.', 'このステーションの曲はまだありません。');
			} else if (action === 'more_like' || action === 'not_this') {
				const added = await steerSoundStation(session, action, signal);
				notice = added
					? tr('Updated the next tracks.', '次の曲を更新しました。')
					: tr('No additional matches.', '追加の候補はありません。');
			}
		} catch (err) {
			if (!signal.aborted) notice = errorMessage(err);
		} finally {
			busy = false;
		}
	}
</script>

{#if !bench}
	<p>
		{tr(
			'By ear becomes available when DN has analysed tracks in your library.',
			'ライブラリの曲が解析されると、音で探す機能を利用できます。'
		)}
	</p>
{:else}
	<div class="bench">
		<div class="seed">
			{#if seed}<span><strong>{seed.title}</strong><small>{seed.artist_name}</small></span>{/if}
			<button
				class="secondary"
				aria-expanded={choosing}
				onclick={() => {
					choosing = !choosing;
					search = '';
				}}
			>
				<Search size={16} aria-hidden="true" />{seed
					? tr('Change track', '曲を変更')
					: tr('Choose a track', '曲を選択')}
			</button>
		</div>
		{#if choosing}
			<label
				>{tr('Search library tracks', 'ライブラリの曲を検索')}<input
					type="search"
					bind:value={search}
				/></label
			>
			{#if searchError}<p role="alert">{searchError}</p>
			{:else if searching}<p role="status">{tr('Searching…', '検索中…')}</p>
			{:else if search.trim().length >= 2 && !found.length}<p>
					{tr('No tracks found.', '曲が見つかりません。')}
				</p>{/if}
			{#each found as track (track.track_id)}
				<button class="result" onclick={() => choose(track)}
					><strong>{track.title}</strong><small>{track.artist_name}</small></button
				>
			{/each}
		{/if}
		{#if loading}<p role="status">{tr('Finding similar tracks…', '似ている曲を検索中…')}</p>
		{:else if issue}<p role="status">
				{issue} <button class="text-button" onclick={() => retry++}>{tr('Retry', '再試行')}</button>
			</p>
		{:else if seed && !matches.length}<p>
				{tr(
					'No analysed tracks sound close to this one yet.',
					'解析済みの曲に似ている曲はまだありません。'
				)}
			</p>
		{:else if match}
			<div class="preview-items">
				{#each matches.slice(0, display?.limit ?? 10) as track (track.track_id)}
					<PreviewItem
						{session}
						title={track.title}
						subtitle={track.artist_name}
						detail={closeness(track)}
						artwork={cover(null, track.album_id)}
						coverSeed={track.album_id || track.track_id}
						label={tr('Tune to ', '選曲: ') + track.title}
						onclick={() => (selected = track.track_id)}
					/>
				{/each}
			</div>
			<div class="tuned" aria-live="polite">
				<strong>{match.title}</strong><small
					>{[match.artist_name, closeness(match), ...match.shared_tags]
						.filter(Boolean)
						.join(' · ')}</small
				>
			</div>
			<div class="actions">
				<button class="primary" disabled={busy} onclick={() => act('play')}
					><Play size={16} aria-hidden="true" />{tr('Play', '再生')}</button
				>
				<button class="secondary" disabled={busy} onclick={() => act('radio')}
					><Radio size={16} aria-hidden="true" />{tr('Start radio', 'ラジオを開始')}</button
				>
				<button class="text-button" aria-expanded={compare} onclick={() => (compare = !compare)}
					>{tr('Compare sound', '音を比較')}</button
				>
			</div>
			{#if compare && seed}
				{#if paths.length}
					<figure>
						<svg
							viewBox="0 0 199 50"
							preserveAspectRatio="none"
							role="img"
							aria-label={tr('Sound comparison', '音の比較')}
						>
							<polyline points={paths[0]} class="original" /><polyline
								points={paths[1]}
								class="similar"
							/>
						</svg>
						<figcaption>
							<span class="original">{seed.title}</span> · <span>{match.title}</span>
						</figcaption>
					</figure>
				{:else}<p role="status">
						{plotIssue || tr('Loading sound comparison…', '比較を読み込み中…')}
					</p>{/if}
			{/if}
		{/if}
		{#if stationActive && current}
			<div class="station">
				<strong>{tr('Playing on this station', 'ステーションで再生中')} · {current.title}</strong>
				<div class="actions">
					<button class="secondary" disabled={busy} onclick={() => act('more_like')}
						>{tr('More like this', '似た曲を増やす')}</button
					>
					<button class="secondary" disabled={busy} onclick={() => act('not_this')}
						>{tr('Not this', 'この曲は除外')}</button
					>
					<button class="text-button" disabled={busy} onclick={() => act('stop')}
						><Pause size={16} aria-hidden="true" />{tr('Stop radio', 'ラジオを停止')}</button
					>
				</div>
			</div>
		{/if}
		{#if notice}<p role="status">{notice}</p>{/if}
	</div>
{/if}

<style>
	.bench,
	.tuned,
	.station,
	label,
	.seed span,
	.result {
		display: grid;
		gap: 0.35rem;
		min-width: 0;
	}
	.bench {
		gap: 0.75rem;
	}
	.seed,
	.actions {
		display: flex;
		flex-wrap: wrap;
		gap: 0.5rem;
		align-items: center;
	}
	.seed {
		justify-content: space-between;
	}
	.result {
		text-align: start;
		padding: 0.5rem 0;
		border-bottom: 1px solid var(--line);
	}
	small,
	figcaption {
		color: var(--muted);
	}
	figure {
		margin: 0;
	}
	svg[role='img'] {
		display: block;
		width: 100%;
		height: 4rem;
	}
	polyline {
		fill: none;
		stroke: var(--text);
		stroke-width: 1.5;
		vector-effect: non-scaling-stroke;
	}
	polyline.original {
		stroke: var(--accent);
		stroke-dasharray: 4 2;
	}
	figcaption .original {
		color: var(--accent);
	}
</style>
