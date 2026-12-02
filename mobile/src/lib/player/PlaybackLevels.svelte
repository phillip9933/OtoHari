<script lang="ts">
	import { Capacitor } from '@capacitor/core';
	import { Image as Artwork } from '@lucide/svelte';
	import { tr } from '../i18n';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { motionDuration } from '../appearance/interface';
	import {
		artworkVisualizerStyle,
		chooseVisualizer,
		visualizerStyles as styles
	} from './visualizerStyle';
	import { nativePlayer } from './native';

	let {
		visible,
		playing,
		onartwork
	}: { visible: boolean; playing: boolean; onartwork?: () => void } = $props();
	const mode = $derived($artworkVisualizerStyle === 'none' ? 'stereo' : $artworkVisualizerStyle);
	const colors = [
		'#5feeff',
		'#53b7ff',
		'#8189ff',
		'#b78dff',
		'#f087fd',
		'#ff82b1',
		'#ff946e',
		'#ffdb71'
	];
	const gradientId = $props.id();
	// Three overlapping ridgelines share the eight measured frequency bands. Each
	// layer emphasizes a different register and stays still between native samples.
	function ribbon(values: number[], layer: number) {
		const center = 1 + layer * 2.5;
		const baseline = 61 + layer * 11;
		const heights = values.map(
			(value, i) => baseline - (value / 255) * (48 - 4 * Math.min(7, Math.abs(i - center)))
		);
		let path = 'M -12 ' + heights[0];
		for (let i = 0; i < heights.length; i++) {
			const next = heights[Math.min(i + 1, heights.length - 1)];
			path += ` Q ${i * 16} ${heights[i]} ${i * 16 + 8} ${(heights[i] + next) / 2}`;
		}
		return path + ' V 100 H -12 Z';
	}
	const labels = ['<125', '125–250', '250–500', '500–1k', '1–2k', '2–4k', '4–8k', '8k+'];
	let element: HTMLElement;
	let onScreen = $state(false);
	let left = $state<number | null>(null),
		right = $state<number | null>(null);
	let bands = $state.raw<number[] | null>(null);
	let history = $state.raw<number[]>([]);
	let waiting = $state(true);
	const frequencies = $derived(mode !== 'stereo' && mode !== 'history');
	$effect(() => {
		const host = element;
		let intersecting = false;
		const update = () => {
			const dialog = Array.from(document.querySelectorAll('dialog[open]')).at(-1);
			onScreen = intersecting && !document.hidden && (!dialog || dialog.contains(host));
		};
		const dialogs = new MutationObserver((changes) => {
			if (
				changes.some(
					(c) =>
						c.type === 'attributes' ||
						[...c.addedNodes, ...c.removedNodes].some((n) => n instanceof HTMLDialogElement)
				)
			)
				update();
		});
		dialogs.observe(document.body, { subtree: true, attributeFilter: ['open'], childList: true });
		const observer = new IntersectionObserver(([entry]) => {
			intersecting = entry.isIntersecting;
			update();
		});
		observer.observe(host);
		document.addEventListener('visibilitychange', update);
		return () => {
			observer.disconnect();
			dialogs.disconnect();
			document.removeEventListener('visibilitychange', update);
		};
	});
	function decibels(rms?: number) {
		return rms === undefined || !Number.isFinite(rms) || rms < 0
			? null
			: Math.max(-60, Math.min(0, 20 * Math.log10(rms)));
	}
	// Playback position updates the player store even when the playing state stays the same.
	// Keep the sampling session alive across those ticks so native frames can accumulate.
	const nativeLevels = Capacitor.isPluginAvailable('DNPlayer');
	const active = $derived(visible && playing && onScreen && nativeLevels);
	$effect(() => {
		const spectrum = frequencies;

		left = right = bands = null;
		history = [];
		waiting = nativeLevels;
		if (!active) return;
		let live = true,
			timer: ReturnType<typeof setTimeout>;
		let samples: number[] = [];
		const start = performance.now();
		async function poll() {
			try {
				const frame = await nativePlayer.playbackLevels({ active: true, spectrum });
				if (!live) return;
				left = decibels(frame.left);
				right = decibels(frame.right);
				bands =
					frame.bands?.length === labels.length &&
					frame.bands.every((v) => Number.isInteger(v) && v >= 0 && v <= 255)
						? frame.bands
						: null;
				if (!spectrum && left !== null && right !== null) {
					samples = [...samples.slice(-47), (Math.max(left, right) + 60) / 60];
					history = samples;
				}
			} catch {
				if (live) left = right = bands = null;
			} finally {
				if (live) {
					waiting = performance.now() - start < 1600;
					timer = setTimeout(poll, motionDuration() === 0 ? 500 : 125);
				}
			}
		}
		void poll();
		return () => {
			live = false;
			clearTimeout(timer);
			void nativePlayer.playbackLevels({ active: false }).catch(() => {});
		};
	});
</script>

<div class="visualizer" data-visualizer={mode} bind:this={element}>
	<div class="chart" role="group" aria-label={tr(styles[mode][0], styles[mode][1])}>
		{#if frequencies && bands}
			{#if mode === 'aurora'}
				<svg
					viewBox="0 0 112 100"
					preserveAspectRatio="none"
					role="img"
					aria-label={tr(...styles.aurora)}
				>
					<defs>
						{#each [['#d8c3ff', '#8a5af5', '#38266f'], ['#72f8f1', '#149fb8', '#07445a'], ['#ffabe7', '#a9418a', '#552c79']] as stops, i (i)}
							<linearGradient
								id={gradientId + '-aurora-' + i}
								x2="0"
								y2="1"
								gradientUnits="objectBoundingBox"
							>
								<stop stop-color={stops[0]} /><stop offset=".32" stop-color={stops[1]} /><stop
									offset="1"
									stop-color={stops[2]}
								/>
							</linearGradient>
						{/each}
					</defs>
					{#each [0, 1, 2] as i (i)}
						<path
							d={ribbon(bands, i)}
							fill={'url(#' + gradientId + '-aurora-' + i + ')'}
							opacity=".9"
						/>
					{/each}
				</svg>
			{:else if mode === 'prism'}
				<svg viewBox="-100 -100 200 200" role="img" aria-label={tr(...styles.prism)}>
					{#each bands as value, i (i)}
						{@const radius = 24 + value * 0.25}
						<g transform={'rotate(' + i * 45 + ')'}>
							<path
								d={`M 0 -12 L ${radius * 0.35} ${-radius * 0.68} L 0 ${-radius} Z`}
								fill={colors[i]}
							/>
							<path
								d={`M 0 -12 L ${-radius * 0.35} ${-radius * 0.68} L 0 ${-radius} Z`}
								fill={colors[(i + 1) % 8]}
								opacity=".52"
							/>
							<circle cy={-radius - 5} r="1.35" fill={colors[i]} />
						</g>
					{/each}
				</svg>
			{:else if mode === 'radial'}
				<svg
					viewBox="-100 -100 200 200"
					aria-label={tr('Radial spectrum', '円形スペクトラム')}
					role="img"
				>
					{#each bands as value, i (i)}
						<path
							d={'M 0 -28 V ' + (-30 - (62 * value) / 255)}
							transform={'rotate(' + i * 45 + ')'}
							stroke={colors[i]}
							stroke-width="10"
							stroke-linecap="round"
						/>
					{/each}
				</svg>
			{:else}
				<div class="bars" class:mirror={mode === 'mirror'}>
					{#each bands as value, i (i)}
						<span
							class="band"
							style:--band-color={colors[i]}
							role="meter"
							aria-label={labels[i] + ' Hz'}
							aria-valuemin={-60}
							aria-valuemax={0}
							aria-valuenow={Math.round(-60 + (60 * value) / 255)}
							aria-valuetext={Math.round(-60 + (60 * value) / 255) + ' dBFS'}
							style:height={Math.max(1, (100 * value) / 255) + '%'}
						></span>
					{/each}
				</div>
			{/if}
		{:else if !frequencies && left !== null && right !== null}
			{#if mode === 'history'}
				<svg
					viewBox="0 0 100 62"
					preserveAspectRatio="none"
					role="img"
					aria-label={tr('Level history', '音量の推移')}
				>
					<defs>
						<linearGradient id={gradientId + '-trace'} x2="1" y2="0">
							<stop stop-color="#9781ff" /><stop offset=".48" stop-color="#f078c1" /><stop
								offset="1"
								stop-color="#6dffef"
							/>
						</linearGradient>
					</defs>
					<polyline
						stroke={'url(#' + gradientId + '-trace)'}
						fill="none"
						stroke-width="1.7"
						points={history
							.map((v, i) => [((48 - history.length + i) * 100) / 47, 60 - 58 * v].join(','))
							.join(' ')}
					/>
				</svg>
			{:else}
				{#each [left, right] as db, i (i)}
					<div class="channel">
						<span>{i ? 'R' : 'L'}</span><meter
							min="-60"
							max="0"
							value={db}
							aria-label={i
								? tr('Right channel', '右チャンネル')
								: tr('Left channel', '左チャンネル')}
							aria-valuetext={Math.round(db) + ' dBFS'}
						></meter>
					</div>
				{/each}
			{/if}
		{:else}
			<p>
				{!playing
					? tr('Paused', '一時停止中')
					: waiting
						? tr('Listening…', '音声を取得中…')
						: tr('Live levels unavailable on this output', 'この出力ではレベルを取得できません')}
			</p>
		{/if}
	</div>
	<div class="controls">
		<InlineChoice selected={mode} label={tr('Visualizer style', 'ビジュアライザーの種類')}
			><select
				aria-label={tr('Visualizer style', 'ビジュアライザーの種類')}
				value={mode}
				onchange={(e) => chooseVisualizer(e.currentTarget.value)}
			>
				{#each Object.entries(styles) as [id, label] (id)}<option value={id}
						>{tr(label[0], label[1])}</option
					>{/each}
			</select></InlineChoice
		>
		{#if onartwork}<button
				class="icon-button"
				aria-label={tr('Show artwork', 'アートワークを表示')}
				onclick={onartwork}><Artwork size={19} /></button
			>{/if}
	</div>
</div>

<style>
	.visualizer {
		color: #eef3ff;
		background: radial-gradient(ellipse at 72% 4%, #292549, transparent 68%), #101420;
		border-radius: var(--radius);
		width: 100%;
		height: 100%;
		min-height: 0;
		flex: 1;
		display: flex;
		flex-direction: column;
	}
	.chart {
		min-height: 0;
		flex: 1;
		display: flex;
		flex-direction: column;
		gap: 0.5rem;
		justify-content: center;
		align-items: center;
		padding: 4%;
	}
	.visualizer[data-visualizer='aurora'] .chart {
		background:
			radial-gradient(ellipse at 70% 70%, #415164, transparent 60%),
			linear-gradient(#191733, #36305e);
		padding: 0;
	}
	.visualizer[data-visualizer='prism'] .chart {
		background: radial-gradient(circle at 50% 52%, #37324e, #111121 75%);
	}
	.chart p {
		margin: 0;
		text-align: center;
		color: #d3d8e8;
	}
	.chart svg {
		width: 100%;
		height: 100%;
		min-height: 0;
	}
	.bars {
		display: flex;
		align-items: flex-end;
		justify-content: center;
		gap: 2%;
		width: 100%;
		height: 100%;
	}
	.bars.mirror {
		align-items: center;
	}
	.band {
		width: 9%;
		box-shadow: 0 0 0.8rem color-mix(in srgb, var(--band-color) 24%, transparent);
		border-radius: 4px;
		background: linear-gradient(
			to top,
			color-mix(in srgb, var(--band-color) 42%, #101525),
			var(--band-color)
		);
	}
	.mirror .band {
		background: linear-gradient(
			to bottom,
			var(--band-color),
			color-mix(in srgb, var(--band-color) 45%, #141429) 50%,
			var(--band-color)
		);
	}
	.channel {
		width: 100%;
		display: flex;
		align-items: center;
		gap: 0.6rem;
	}
	meter {
		flex: 1;
		height: 1.2rem;
		min-width: 0;
		appearance: none;
	}
	meter::-webkit-meter-bar {
		border: 0;
		border-radius: 1rem;
		background: color-mix(in srgb, var(--text) 15%, transparent);
	}
	meter::-webkit-meter-optimum-value {
		background: linear-gradient(90deg, #55dced, #8987ff 55%, #ff9b9d);
		border-radius: 1rem;
	}
	.controls {
		display: flex;
		justify-content: center;
		align-items: center;
		gap: 0.35rem;
		padding: 0.3rem;
	}
</style>
