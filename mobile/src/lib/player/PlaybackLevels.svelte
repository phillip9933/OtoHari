<script lang="ts">
	import { Capacitor } from '@capacitor/core';
	import { tr } from '../i18n';
	import { motionDuration } from '../appearance/interface';
	import { artworkVisualizerStyle, visualizerStyles as styles } from './visualizerStyle';
	import { nativePlayer } from './native';
	import { visualizerCanvas } from './visualizerCanvas';

	let { visible, playing }: { visible: boolean; playing: boolean } = $props();
	const mode = $derived($artworkVisualizerStyle === 'none' ? 'stereo' : $artworkVisualizerStyle);
	const labels = ['<125', '125–250', '250–500', '500–1k', '1–2k', '2–4k', '4–8k', '8k+'];
	let element: HTMLElement;
	let onScreen = $state(false);
	let left = $state<number | null>(null),
		right = $state<number | null>(null);
	let bands = $state.raw<number[] | null>(null);
	let waiting = $state(true);
	const frequencies = $derived(mode !== 'stereo' && mode !== 'history');
	const label = $derived(tr(styles[mode][0], styles[mode][1]));
	const barMode = $derived(mode === 'spectrum' || mode === 'mirror');
	const hasFrame = $derived(frequencies ? !!bands : left !== null && right !== null);
	let canvas = $state<HTMLCanvasElement>();
	let painter: ReturnType<typeof visualizerCanvas>;
	$effect(() => {
		const style = mode;
		if (!canvas) return;
		painter = visualizerCanvas(canvas, style);
		return () => {
			painter?.destroy();
			painter = undefined;
		};
	});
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
		painter?.clear();
		waiting = nativeLevels;
		if (!active) return;
		let live = true,
			timer: ReturnType<typeof setTimeout>;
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
				if (spectrum ? bands : left !== null && right !== null) {
					painter?.sample(
						{
							bands,
							levels: [((left ?? -60) + 60) / 60, ((right ?? -60) + 60) / 60]
						},
						motionDuration() === 0
					);
				} else {
					painter?.clear();
				}
			} catch {
				if (live) {
					left = right = bands = null;
					painter?.clear();
				}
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
	<div
		class="chart"
		role={hasFrame && !barMode && mode !== 'stereo' ? 'img' : 'group'}
		aria-label={label}
	>
		<canvas bind:this={canvas} class:ready={hasFrame} aria-hidden="true"></canvas>
		{#if barMode && bands}
			<div class="sr-only">
				{#each bands as value, i (i)}
					{@const db = Math.round(-60 + (60 * value) / 255)}
					<span
						role="meter"
						aria-label={labels[i] + ' Hz'}
						aria-valuemin={-60}
						aria-valuemax={0}
						aria-valuenow={db}
						aria-valuetext={db + ' dBFS'}
					></span>
				{/each}
			</div>
		{:else if mode === 'stereo' && left !== null && right !== null}
			<div class="sr-only">
				{#each [left, right] as db, i (i)}
					<meter
						min="-60"
						max="0"
						value={db}
						aria-label={i
							? tr('Right channel', '右チャンネル')
							: tr('Left channel', '左チャンネル')}
						aria-valuetext={Math.round(db) + ' dBFS'}
					></meter>
				{/each}
			</div>
		{/if}
		{#if !hasFrame}
			<p>
				{!playing
					? tr('Paused', '一時停止中')
					: waiting
						? tr('Listening…', '音声を取得中…')
						: tr('Live levels unavailable on this output', 'この出力ではレベルを取得できません')}
			</p>
		{/if}
	</div>
</div>

<style>
	.visualizer {
		color: #e3e9f8;
		background:
			radial-gradient(ellipse at 50% 63%, #151329, transparent 66%),
			linear-gradient(155deg, #0b1019, #05070d 70%);
		border-radius: var(--radius);
		overflow: hidden;
		width: 100%;
		height: 100%;
		min-height: 0;
		flex: 1;
		display: flex;
		flex-direction: column;
	}
	.chart {
		position: relative;
		flex: 1;
		min-height: 0;
		display: grid;
		place-items: center;
	}
	.chart p {
		margin: 0;
		padding-inline: 5%;
		text-align: center;
	}
	canvas {
		position: absolute;
		inset: 0;
		width: 100%;
		height: 100%;
		visibility: hidden;
		pointer-events: none;
	}
	canvas.ready {
		visibility: visible;
	}
</style>
