<script lang="ts">
	import type { Snippet } from 'svelte';
	import { tr } from '../i18n';
	import RotaryControl from './RotaryControl.svelte';
	import Turntable from './Turntable.svelte';
	import type { Section } from '../boards/layout';

	let {
		mechanism,
		finish = 'theme',
		deckDesign,
		armDesign,
		recordCoverage,
		spinArtwork,
		recordSpeed,
		haptics = 'soft',
		trackKey,
		playing,
		duration,
		position,
		stamp,
		onseek,
		onpreview,
		ontoggle,
		children
	}: {
		mechanism: Exclude<Section['artworkStyle'], 'cover' | undefined>;
		finish?: Section['artworkFinish'];
		deckDesign?: Section['deckDesign'];
		armDesign?: Section['armDesign'];
		recordCoverage?: Section['recordCoverage'];
		spinArtwork?: boolean;
		recordSpeed?: Section['recordSpeed'];
		haptics?: Section['buttonHaptics'];
		trackKey: string;
		playing: boolean;
		duration: number;
		position: number;
		stamp: (time: number) => string;
		onseek: (time: number) => void;
		onpreview: (time: number | null) => void;
		ontoggle?: () => void;
		children: Snippet<[onimage?: (image: HTMLImageElement) => void]>;
	} = $props();

	function seek(seconds: number) {
		onpreview(null);
		if (duration > 0) onseek(seconds);
	}
</script>

{#snippet seekDial(face?: Snippet)}
	{#key trackKey}
		<RotaryControl
			label={tr('Seek dial', '再生位置ダイヤル')}
			description={stamp(position) + ' / ' + stamp(duration)}
			max={duration}
			step={Math.min(1, duration || 1)}
			value={position}
			disabled={!duration}
			{onpreview}
			oncommit={seek}
			oncancel={() => onpreview(null)}
			{haptics}
			{face}
		/>
	{/key}
{/snippet}

{#snippet spindle()}<span class="spindle">{@render children(undefined)}</span>{/snippet}

<div class="artwork" data-part="hardware-artwork" data-finish={finish} data-mechanism={mechanism}>
	{#if mechanism === 'record'}
		<div class="wheel-well">{@render seekDial(spindle)}</div>
	{:else if mechanism === 'turntable'}
		<div class="turntable-assembly">
			{#key trackKey}
				<Turntable {deckDesign} {armDesign} {recordCoverage} {spinArtwork} {recordSpeed} {playing} {position} {duration} {ontoggle} {children} />
			{/key}
		</div>
	{:else}
		<div class="assembly">
			<div class="cassette" class:playing>
				<span class="cassette-screw first" aria-hidden="true"></span>
				<span class="cassette-screw last" aria-hidden="true"></span>
				<span class="reel" aria-hidden="true"><span></span></span>
				<div class="cassette-label">{@render children(undefined)}</div>
				<span class="reel" aria-hidden="true"><span></span></span>
			</div>
			<div class="seek-controls">{@render seekDial()}</div>
		</div>
	{/if}
</div>

<style>
	.artwork {
		--body-top: #333c41;
		--body-bottom: #242b30;

		--well: #161a1d;

		--jog-ring: #758087;
		--jog-light: #9eacb5;
		--jog-mid: #606d75;
		--jog-dark: #303a41;
		--light: #ff9e64;
		--accent: var(--light);
		--dn-focus: var(--light);
		display: grid;
		place-items: center;
		container-type: size;
		width: 100%;
		height: 100%;
		min-width: 0;
		min-height: 0;
		overflow: hidden;
		border-radius: inherit;
		background:
			repeating-linear-gradient(0deg, transparent 0 2px, #ffffff06 3px, transparent 4px),
			linear-gradient(145deg, var(--body-top), var(--body-bottom));
	}
	.assembly {
		position: relative;
		width: min(94cqw, 148cqh);
	}
	.artwork[data-finish='theme'],
	.artwork[data-finish='theme'] :global(.turntable),
	:global([data-player-finish='graphite']) .artwork[data-finish='graphite'],
	:global([data-player-finish='silver']) .artwork[data-finish='silver'],
	:global([data-player-finish='walnut']) .artwork[data-finish='walnut'],
	.artwork[data-finish='walnut'] :global(.turntable),
	:global([data-player-finish='graphite']) .artwork[data-finish='graphite'] :global(.turntable),
	:global([data-player-finish='silver']) .artwork[data-finish='silver'] :global(.turntable) {
		background: none;
	}
	.turntable-assembly {
		width: min(96cqw, 96cqh);
	}
	.seek-controls {
		position: absolute;
		inset: auto 1.5% 2% auto;
		--rotary-size: min(44px, 28cqh, 25cqw);
	}
	.cassette-label {
		aspect-ratio: 1;
	}
	.artwork[data-finish='walnut'] {
		background: url('./walnut-veneer.webp') center / cover;
	}
	.artwork[data-finish='silver'] {
		--body-top: #c8ccc9;
		--body-bottom: #a9b0ad;

		--well: #2c353a;

		--jog-ring: #929c9d;
		--jog-light: #eef4f1;
		--jog-mid: #b7c2c1;
		--jog-dark: #667779;
		--light: #ffac75;
	}
	.wheel-well {
		width: min(94cqw, 94cqh);
		border-radius: 50%;
		aspect-ratio: 1;
		--rotary-size: 100%;
		border: 1px solid #151c20;
		background: var(--well);
		box-shadow:
			0 7px 15px #0005,
			inset 0 0 8px #000b,
			0 1px 2px #ffffff64;
	}
	.wheel-well :global(.wheel) {
		width: 100%;
		border-radius: 50%;
		background: var(--well);
	}
	.wheel-well :global(.wheel)::before,
	.wheel-well :global(.wheel)::after {
		content: '';
		position: absolute;
		inset: 0;
		border-radius: inherit;
		pointer-events: none;
	}
	.wheel-well :global(.wheel)::before {
		background: repeating-conic-gradient(
			from 225deg,
			#a8b4b5 0deg 0.6deg,
			transparent 0.8deg 11.25deg
		);
		mask-image: conic-gradient(from 225deg, #000 0deg 270deg, transparent 270deg);
	}
	.wheel-well :global(.wheel)::after {
		background: conic-gradient(
			from 225deg,
			var(--light) var(--knob-progress),
			transparent var(--knob-progress)
		);
		mask-image: radial-gradient(farthest-side, transparent calc(100% - 5px), #000 calc(100% - 4px));
	}
	.wheel-well :global(.knob-face) {
		width: 88%;
		border: 4px solid var(--jog-ring);
		background:
			repeating-radial-gradient(circle, #ffffff12 0 1px, transparent 1px 2.75px),
			conic-gradient(
				from 42deg,
				var(--jog-light),
				var(--jog-mid) 58deg,
				var(--jog-dark) 135deg,
				var(--jog-mid) 193deg,
				var(--jog-light) 244deg,
				var(--jog-dark) 306deg,
				var(--jog-light)
			);
		box-shadow:
			0 0 0 5px #171b1e,
			0 3px 14px #000b,
			inset 0 1px 2px #fff7,
			inset 0 0 0 2px #0006;
	}
	.wheel-well :global(.knob-face .needle) {
		inset: 4.5% 49% auto;
		height: 7%;
		background: #fff0dc;
		box-shadow: 0 0 5px #0009;
	}
	.spindle {
		display: block;
		width: 53%;
		aspect-ratio: 1;
		border-radius: 50%;
		overflow: hidden;
		border: 3px solid #252e33;
		box-shadow:
			0 0 0 1px #d5d9d780,
			0 3px 9px #0009;
		transform: rotate(calc(-1 * var(--needle-angle)));
	}
	.seek-controls :global(.knob) {
		background: var(--well);
	}
	.seek-controls :global(.knob-face) {
		background: conic-gradient(
			var(--jog-mid),
			var(--jog-light),
			var(--jog-mid),
			var(--jog-dark),
			var(--jog-mid)
		);
		border-color: var(--jog-ring);
	}
	.seek-controls :global(.knob::after) {
		display: none;
	}
	.cassette {
		position: relative;
		display: grid;
		grid-template-columns: 1fr 1fr 1fr;
		align-items: center;
		gap: 5%;
		padding: 11% 8%;
		width: 100%;
		aspect-ratio: 1.66;
		border-radius: 0.95rem;
		border: 1px solid #131918;
		background:
			linear-gradient(142deg, #a8bcb632 12%, transparent 50%) padding-box,
			repeating-linear-gradient(0deg, #fff0 0 2px, #ffffff06 3px),
			linear-gradient(#354342, #162122 63%, #101819);
		box-shadow:
			inset 0 0 0 4px #b2c4c32a,
			inset 0 0 22px #000e,
			inset 0 1px 3px #fff8,
			0 8px 14px #0007;
	}
	.cassette-screw {
		position: absolute;
		width: 0.47rem;
		aspect-ratio: 1;
		border-radius: 50%;
		background: linear-gradient(155deg, #62706e 36%, #111919 38% 58%, #62706e 60%);
		box-shadow: 0 0 0 1px #000;
	}
	.cassette-screw.first {
		top: 9%;
		left: 5.5%;
	}
	.cassette-screw.last {
		bottom: 9%;
		right: 5.5%;
	}
	.cassette-label {
		border-radius: 4px;
		overflow: hidden;
		border: 1px solid #849693;
		box-shadow: 0 1px 8px #0009;
	}
	.reel {
		display: grid;
		place-items: center;
		aspect-ratio: 1;
		border-radius: 50%;
		background: repeating-radial-gradient(circle, #222b28 0 2px, #455149 3px 4px);
		box-shadow:
			inset 0 0 0 3px #222e2b,
			0 0 0 1px #919c9270,
			0 3px 6px #000b;
	}
	.reel span {
		width: 63%;
		aspect-ratio: 1;
		border-radius: 50%;
		background:
			radial-gradient(circle, #131d1d 0 26%, #7d8981 28% 34%, transparent 36%),
			repeating-conic-gradient(from 22deg, #adb8ad 0 24deg, #2d3b3b 25deg 58deg);
		box-shadow:
			0 0 0 2px #7b8984,
			inset 0 0 4px #0009;
		animation: spool-turn 4s linear infinite paused;
	}
	.playing .reel span {
		animation-play-state: running;
	}
	.reel:last-child span {
		animation-duration: 3.1s;
	}
	@keyframes spool-turn {
		to {
			transform: rotate(1turn);
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.reel span {
			animation: none;
		}
	}
</style>
