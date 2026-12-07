<script lang="ts">
	import { player } from '../player';
	import { tr, uiText } from '../i18n';
	import type { Section } from '../boards/layout';
	import { controlColors } from './controlColors';
	import RotaryControl from './RotaryControl.svelte';

	let {
		section,
		sample,
		onerror
	}: { section: Section; sample: boolean; onerror: (error: unknown) => void } = $props();
	let volume = $state(1);
	let adjustable = $state(false);
	let pending = $state(false);
	let preview = $state<number | null>(null);
	let revision = 0;
	let queued: number | null = null;
	let volumeRoute: string | undefined;
	const colors = $derived(controlColors(section));
	const shown = $derived(sample ? 70 : (preview ?? Math.round(volume * 100)));

	$effect(() => {
		if (sample) return;
		let active = true;
		async function read() {
			const requested = revision;
			try {
				const result = await player.volume();
				if (active && requested === revision && !pending) {
					volume = result.volume;
					adjustable = result.adjustable;
					volumeRoute = result.route;
				}
			} catch {
				if (active && requested === revision && !pending) adjustable = false;
			}
		}
		void read();
		const check = setInterval(() => {
			if (!document.hidden && !pending) void read();
		}, 2000);
		return () => {
			active = false;
			clearInterval(check);
		};
	});

	// Keep only the newest drag position while the output applies the previous one.
	async function change(percent: number) {
		if (sample || !adjustable || percent === (preview ?? Math.round(volume * 100))) return;
		revision++;
		preview = percent;
		queued = percent;
		if (pending) return;
		pending = true;
		const route = volumeRoute;
		try {
			while (queued !== null) {
				const next = queued;
				queued = null;
				const result = await player.volume(next / 100, route);
				volume = result.volume;
				adjustable = result.adjustable;
				volumeRoute = result.route;
				if (!adjustable || result.route !== route) break;
				// Limit native and remote volume writes to 20 per second.
				await new Promise<void>((resolve) => setTimeout(resolve, 50));
			}
		} catch (error) {
			onerror(error);
		} finally {
			queued = null;
			pending = false;
			preview = null;
		}
	}
</script>

<div
	class="volume"
	class:colored={!!colors}
	class:rotary={section.rotary}
	style:--control-face={colors?.face}
	style:--control-indicator={colors?.indicator}
	style:--dial-limit={section.iconMode === 'fill'
		? 'min(var(--player-tile-width, 100cqw), var(--player-tile-height, 100cqh))'
		: (section.knobSize ?? section.iconSize ?? 48) + 'px'}
	data-part="player-volume"
>
	{#if section.rotary}
		<RotaryControl
			knobStyle={section.knobStyle}
			label={uiText('Volume')}
			description={shown + '%'}
			max={100}
			step={1}
			value={shown}
			disabled={sample || !adjustable}
			haptics={sample ? 'off' : (section.buttonHaptics ?? 'soft')}
			onpreview={change}
			oncommit={change}
		/>
	{:else}
		<input type="range" min="0" max="100" value={shown}
			aria-label={uiText('Volume')}
			aria-valuetext={shown + '%'}
			disabled={sample || !adjustable}
			oninput={(event) => void change(event.currentTarget.valueAsNumber)}
			onchange={(event) => void change(event.currentTarget.valueAsNumber)} />
	{/if}
	{#if sample || adjustable}
		<span>{shown}%</span>
	{:else}
		<span>{tr('Use output volume', '出力側で音量を調整')}</span>
	{/if}
</div>

<style>
	.volume {
		display: grid;
		width: 100%;
		min-width: 0;
		justify-items: center;
		font-size: 0.75rem;
		font-variant-numeric: tabular-nums;
	}
	.volume.rotary {
		--rotary-size: max(4px, min(var(--player-tile-width, 100cqw), calc(var(--player-tile-height, 100cqh) - 1.1rem), var(--dial-limit)));
	}
	.volume :global(.knob-face) {
		--knob-color: var(--player-key-face, #86939b);
		--control-dial-background: conic-gradient(from 35deg, var(--knob-color), #54636b, var(--knob-color), #dae2e5, var(--knob-color));
	}
	input { width: 100%; margin: 0; accent-color: var(--accent); }
	.volume.colored :global(.knob-face) { --control-dial-background: var(--control-face); border-color: var(--control-face); }
	.colored > input {
		appearance: none;
		height: 32px;
		padding: 0;
		border: 0;
		background: transparent;
	}
	.colored > input::-webkit-slider-runnable-track {
		background: var(--control-face);
		height: 6px;
		border-radius: 3px;
	}
	.colored > input::-webkit-slider-thumb {
		appearance: none;
		width: 18px;
		height: 18px;
		margin-top: -6px;
		border: 2px solid var(--control-face);
		border-radius: 50%;
		background: var(--control-indicator);
	}
</style>
