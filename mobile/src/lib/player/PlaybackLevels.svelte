<script lang="ts">
	import { Capacitor } from '@capacitor/core';
	import { tr } from '../i18n';
	import PlayerSheet from './PlayerSheet.svelte';
	import { Maximize2 } from '@lucide/svelte';
	import { motionDuration } from '../appearance/interface';
	import { nativePlayer } from './native';

	let { visible, playing, sample }: { visible: boolean; playing: boolean; sample: boolean } =
		$props();
	let element: HTMLElement;
	let full = $state(false);
	let spectrum = $state(localStorage.getItem('otohari.player.spectrum') === 'true');
	let bands = $state.raw<number[] | null>(null);
	const labels = ['<125', '125–250', '250–500', '500–1k', '1–2k', '2–4k', '4–8k', '8k+'];
	function setMode(next: boolean) {
		spectrum = next;
		localStorage.setItem('otohari.player.spectrum', String(next));
	}
	let onScreen = $state(false);
	let left = $state<number | null>(null),
		right = $state<number | null>(null);
	$effect(() => {
		let intersecting = false;
		const update = () => {
			const dialog = Array.from(document.querySelectorAll('dialog[open]')).at(-1);
			onScreen = intersecting && !document.hidden && (!dialog || element.contains(dialog));
		};
		const sheets = new MutationObserver(update);
		sheets.observe(document.body, { subtree: true, attributeFilter: ['open'] });
		const observer = new IntersectionObserver(([entry]) => {
			intersecting = entry.isIntersecting;
			update();
		});
		observer.observe(element);
		document.addEventListener('visibilitychange', update);
		return () => {
			observer.disconnect();
			sheets.disconnect();
			document.removeEventListener('visibilitychange', update);
		};
	});
	$effect(() => {
		const frequencies = spectrum;
		left = right = null;
		bands = null;
		if (sample || !visible || !playing || !onScreen || !Capacitor.isPluginAvailable('DNPlayer'))
			return;
		let live = true,
			timer: ReturnType<typeof setTimeout>;
		async function poll() {
			try {
				const frame = await nativePlayer.playbackLevels({ active: true, spectrum: frequencies });
				if (live) {
					left = decibels(frame.left);
					right = decibels(frame.right);
					bands =
						frame.bands?.length === labels.length &&
						frame.bands.every((v) => Number.isInteger(v) && v >= 0 && v <= 255)
							? frame.bands
							: null;
				}
			} catch {
				if (live) {
					left = right = null;
					bands = null;
				}
			} finally {
				if (live) timer = setTimeout(poll, motionDuration() === 0 ? 500 : 125);
			}
		}
		void poll();
		return () => {
			live = false;
			clearTimeout(timer);
			void nativePlayer.playbackLevels({ active: false }).catch(() => {});
		};
	});
	function decibels(rms?: number) {
		if (rms === undefined || !Number.isFinite(rms) || rms < 0) return null;
		return Math.min(0, Math.max(-60, 20 * Math.log10(rms)));
	}
	const channels = $derived(sample ? [-12, -18] : [left, right]);
	const displayBands = $derived(sample ? [80, 125, 150, 185, 175, 140, 110, 80] : bands);
</script>

{#snippet chart()}
	{#if spectrum && displayBands}
		<div class="spectrum" role="group" aria-label={tr('Frequency spectrum', '周波数スペクトラム')}>
			{#each displayBands as value, i (labels[i])}
				<div
					class="band"
					role="meter"
					aria-label={labels[i] + ' Hz'}
					aria-valuemin={-60}
					aria-valuemax={0}
					aria-valuenow={Math.round(-60 + (60 * value) / 255)}
					aria-valuetext={Math.round(-60 + (60 * value) / 255) + ' dBFS'}
					style:--fill={(100 * value) / 255 + '%'}
				></div>
			{/each}
		</div>
	{:else if !spectrum && channels[0] !== null && channels[1] !== null}
		{#each channels as db, index (index)}
			<div class="channel">
				<span aria-hidden="true">{index ? 'R' : 'L'}</span>
				<meter
					min="-60"
					max="0"
					value={db ?? -60}
					aria-label={index
						? tr('Right channel', '右チャンネル')
						: tr('Left channel', '左チャンネル')}
					aria-valuetext={Math.round(db ?? -60) + ' dBFS'}
				></meter>
			</div>
		{/each}
	{:else}
		<small
			>{playing
				? tr('Live levels unavailable on this output', 'この出力ではレベルを取得できません')
				: tr('Paused', '一時停止中')}</small
		>
	{/if}
{/snippet}

<div bind:this={element} class="tile">
	<div
		class="levels"
		role="group"
		aria-label={spectrum
			? tr('Frequency spectrum', '周波数スペクトラム')
			: tr('Stereo level meter', 'ステレオレベルメーター')}
	>
		{@render chart()}
	</div>
	{#if !sample}
		<button
			class="expand"
			aria-label={tr('Expand playback visualizer', '再生ビジュアライザーを拡大')}
			onclick={() => (full = true)}
		>
			<Maximize2 size={13} aria-hidden="true" />
		</button>
	{/if}

	{#if full && visible}
		<PlayerSheet
			title={tr('Playback visualizer', '再生ビジュアライザー')}
			fullScreen
			onclose={() => (full = false)}
		>
			<div class="modes" role="group" aria-label={tr('Display', '表示')}>
				<button aria-pressed={!spectrum} onclick={() => setMode(false)}
					>{tr('Stereo levels', 'ステレオレベル')}</button
				>
				<button aria-pressed={spectrum} onclick={() => setMode(true)}
					>{tr('Frequency spectrum', '周波数スペクトラム')}</button
				>
			</div>
			<div
				class="expanded levels"
				role="group"
				aria-label={tr('Decoded audio levels', 'デコード音声レベル')}
			>
				{@render chart()}
				{#if spectrum && displayBands}
					<div class="axis" aria-hidden="true">
						{#each labels as label (label)}<span>{label}</span>{/each}
					</div>
					<small>{tr('Frequency (Hz)', '周波数 (Hz)')}</small>
				{:else if !spectrum && channels[0] !== null}
					<div class="scale" aria-hidden="true">
						<span>−60</span><span>−30</span><span>0 dBFS</span>
					</div>
				{/if}
			</div>
		</PlayerSheet>
	{/if}
</div>

<style>
	.tile {
		position: relative;
		width: 100%;
	}
	.expand {
		position: absolute;
		inset: 0;
		width: 100%;
		border: 0;
		padding: 0;
		background: transparent;
		display: flex;
		align-items: flex-start;
		justify-content: flex-end;
		color: inherit;
	}
	.tile:has(.expand) .levels {
		width: calc(100% - 1.25rem);
	}
	.modes {
		display: flex;
		justify-content: center;
		flex-wrap: wrap;
		gap: 0.5rem;
	}
	.modes button[aria-pressed='true'] {
		color: var(--on-accent);
		background: var(--accent);
	}
	.expanded {
		min-height: 60dvh;
	}
	.expanded .channel {
		font-size: 1rem;
		margin-block: 0.4rem;
	}
	.expanded meter {
		height: 1.25rem;
	}
	.scale,
	.axis {
		display: flex;
		justify-content: space-between;
		font-size: 0.75rem;
	}
	.axis {
		display: grid;
		grid-template-columns: repeat(8, 1fr);
		justify-items: center;
		font-size: clamp(0.55rem, 2.2vw, 0.9rem);
	}
	.spectrum {
		display: grid;
		height: 1.75rem;
		grid-template-columns: repeat(8, minmax(0, 1fr));
		gap: 2px;
	}
	.expanded .spectrum {
		height: 35dvh;
		gap: 0.3rem;
	}
	.band {
		border-radius: 0.15rem;
		background: linear-gradient(
			to top,
			var(--accent) var(--fill),
			color-mix(in srgb, currentColor 12%, transparent) var(--fill)
		);
	}

	.levels {
		width: 100%;
		min-width: 0;
		display: grid;
		align-content: center;
		gap: 0.2rem;
	}
	.channel {
		display: grid;
		grid-template-columns: 1em 1fr;
		align-items: center;
		gap: 0.35rem;
		font-size: 0.75em;
		line-height: 1;
	}
	meter {
		appearance: none;
		width: 100%;
		height: 0.45rem;
		border: 0;
		background: transparent;
	}
	meter::-webkit-meter-bar {
		height: 100%;
		background: color-mix(in srgb, currentColor 18%, transparent);
		border: none;
		border-radius: 1rem;
	}
	meter::-webkit-meter-optimum-value {
		background: var(--accent, currentColor);
		border-radius: inherit;
	}
	small {
		text-align: center;
	}
</style>
