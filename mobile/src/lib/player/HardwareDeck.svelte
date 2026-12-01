<script lang="ts">
	import { ChevronDown, Disc3 } from '@lucide/svelte';
	import type { Snippet } from 'svelte';
	import { tr, uiText } from '../i18n';
	import RotaryControl from './RotaryControl.svelte';
	import Turntable from './Turntable.svelte';
	import { deckFeedback } from './deckFeedback';
	import type { PlayerLook } from './playerLook';

	let {
		trackKey,
		look,
		playing,
		engaged,
		duration,
		position,
		stamp,
		onseek,
		onpreview,
		oncollapse,
		readout,
		mechanism,
		transport,
		utility
	}: {
		trackKey: string;
		look: PlayerLook;
		playing: boolean;
		engaged: boolean;
		duration: number;
		position: number;
		stamp: (time: number) => string;
		onseek: (time: number) => void;
		onpreview: (time: number | null) => void;
		oncollapse: () => void;
		readout: Snippet;
		mechanism: Snippet;
		transport: Snippet<[(kind?: 'key' | 'dial') => void]>;
		utility: Snippet<[(kind?: 'key' | 'dial') => void]>;
	} = $props();

	const turntable = $derived(look.style === 'turntable');

	function seek(seconds: number) {
		onpreview(null);
		if (duration > 0) onseek(seconds);
	}
	let lastTick = -Infinity;
	function feedback(kind: 'key' | 'dial' = 'key') {
		if (kind === 'dial') {
			const now = performance.now();
			if (now - lastTick < 45) return;
			lastTick = now;
		}
		deckFeedback(look.haptics, kind);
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
			ontick={() => feedback('dial')}
			{face}
		/>
	{/key}
{/snippet}

{#snippet compactSeek()}
	<div class="seek-controls">
		{@render seekDial()}
		<span>{tr('Seek', '再生位置')}</span>
	</div>
{/snippet}

{#snippet spindle()}
	<span class="spindle">{@render mechanism()}</span>
{/snippet}

{#snippet eject()}
	<button
		type="button"
		class="eject"
		aria-label={uiText('Close player')}
		onclick={() => {
			feedback();
			oncollapse();
		}}
	>
		<ChevronDown size={19} />
	</button>
{/snippet}

{#snippet status()}
	<span class="status"
		><span class:lit={playing}></span>{playing
			? tr('Playing', '再生中')
			: tr('Paused', '一時停止中')}</span
	>
{/snippet}

{#snippet legacyScreen()}
	<div class="screen">
		<div class="screen-top">
			{@render status()}
			{@render eject()}
		</div>
		{@render readout()}
	</div>
{/snippet}

{#snippet controls()}
	<div
		class="transport"
		data-part="hardware-transport"
		role="group"
		aria-label={tr('Playback controls', '再生操作')}
	>
		{@render transport(feedback)}
	</div>
	<div
		class="utility"
		role="group"
		aria-label={tr('Player shortcuts', 'プレーヤーのショートカット')}
	>
		{@render utility(feedback)}
	</div>
{/snippet}

<div
	class="deck"
	class:listening-room={turntable}
	data-part="hardware-deck"
	data-finish={look.finish}
	data-mechanism={look.style}
>
	{#if turntable}
		<div class="turntable-toolbar">
			{@render eject()}
			{@render status()}
		</div>
	{:else}
		{@render legacyScreen()}
	{/if}
	<div class="bay" class:engaged>
		{#if engaged}
			<div class="media-window" data-gesture-scroll>{@render mechanism()}</div>
		{:else if look.style === 'cassette'}
			<div class="mechanism-assembly">
				<div class="cassette" class:playing>
					<span class="cassette-screw first" aria-hidden="true"></span>
					<span class="cassette-screw last" aria-hidden="true"></span>
					<span class="reel" aria-hidden="true"><span></span></span>
					<div class="cassette-label">{@render mechanism()}</div>
					<span class="reel" aria-hidden="true"><span></span></span>
				</div>
				{@render compactSeek()}
			</div>
		{:else if turntable}
			<div class="mechanism-assembly turntable-assembly">
				<Turntable {playing} progress={duration > 0 ? position / duration : 0}>
					{@render mechanism()}
				</Turntable>
				<div class="cue-dial">{@render compactSeek()}</div>
			</div>
		{:else}
			<div class="wheel-well">
				{@render seekDial(spindle)}
			</div>
			{#if duration > 0}<span class="calibration"
					><Disc3 size={12} aria-hidden="true" />{tr('Turn to seek', '回して再生位置を調整')}</span
				>{/if}
		{/if}
	</div>
	{#if turntable}
		<div class="turntable-tray">
			<div class="screen">{@render readout()}</div>
			{@render controls()}
		</div>
	{:else}
		{@render controls()}
	{/if}
</div>

<style>
	.deck {
		--body-top: #333c41;
		--body-bottom: #242b30;
		--edge-line: #657078;
		--face-ink: #e4e8e6;
		--face-muted: #bcc7c9;
		--well: #161a1d;
		--key-top: #465057;
		--key-bottom: #343c42;
		--key-seam: #101519;
		--jog-ring: #758087;
		--jog-light: #9eacb5;
		--jog-mid: #606d75;
		--jog-dark: #303a41;
		--light: #ff9e64;
		--accent: var(--light);
		--dn-focus: var(--light);
		--spacing: clamp(0.55rem, 2dvh, 0.9rem);
		display: grid;
		grid-template: 'screen' auto 'bay' minmax(0, 1fr) 'transport' auto 'utility' auto / minmax(
				0,
				1fr
			);
		height: 100%;
		min-height: 0;
		gap: var(--spacing);
		padding: clamp(0.65rem, 4vw, 1.3rem);
		border-radius: 1.35rem;
		border: 1px solid var(--edge-line);
		color: var(--face-ink);
		background:
			repeating-linear-gradient(0deg, #fff0 0 2px, #ffffff07 3px, #fff0 4px),
			radial-gradient(ellipse at 15% -20%, #ffffff10, transparent 70%),
			linear-gradient(var(--body-top), var(--body-bottom));
		box-shadow:
			inset 0 1px 1px #ffffff38,
			inset 0 -3px 5px #0005,
			0 9px 24px #0005;
	}
	.deck[data-finish='silver'] {
		--body-top: #c8ccc9;
		--body-bottom: #a9b0ad;
		--edge-line: #d6dad8;
		--face-ink: #192126;
		--face-muted: #40494c;
		--well: #2c353a;
		--key-top: #dce1de;
		--key-bottom: #a8afae;
		--key-seam: #626e72;
		--jog-ring: #929c9d;
		--jog-light: #eef4f1;
		--jog-mid: #b7c2c1;
		--jog-dark: #667779;
		--light: #ffac75;
	}
	.screen {
		grid-area: screen;
		min-width: 0;
		padding: 0.38rem 0.9rem 0.72rem;
		border: 1px solid #111719;
		border-radius: 0.8rem;
		color: #f2f5ed;
		background: linear-gradient(145deg, #253133 0, #141e22 47%, #11191c);
		box-shadow:
			inset 0 3px 8px #000a,
			0 1px 1px #ffffff38;
	}
	.deck:not(.listening-room) .screen {
		--muted: #aebcbc;
		--heading: #f2f5ed;
		--dn-title: #f2f5ed;
	}
	.screen-top {
		display: flex;
		min-height: 44px;
		align-items: center;
		justify-content: space-between;
	}
	.status,
	.calibration,
	.seek-controls {
		display: flex;
		align-items: center;
		gap: 0.45rem;
		font:
			600 0.64rem/1.2 ui-monospace,
			monospace;
		letter-spacing: 0.13em;
		text-transform: uppercase;
	}
	.status {
		color: #ccd9d6;
	}
	.status span {
		width: 5px;
		height: 5px;
		border-radius: 50%;
		background: #7b8b8b;
	}
	.status span.lit {
		background: var(--light);
		box-shadow: 0 0 8px var(--light);
	}
	.eject {
		display: grid;
		place-items: center;
		border-radius: 7px;
		min-width: 44px;
		min-height: 44px;
		color: #dce5e1;
	}
	.eject:active {
		color: var(--light);
		background: #0004;
	}
	.screen :global(.deck-song) {
		margin: 0;
		font-size: clamp(1.13rem, 5vw, 1.43rem);
		letter-spacing: -0.035em;
		color: inherit;
	}
	.screen :global(.deck-song button),
	.screen :global(.deck-credit button) {
		display: block;
		width: 100%;
		overflow: hidden;
		text-overflow: ellipsis;
		white-space: nowrap;
		min-height: 0;
	}
	.screen :global(.deck-credit) {
		display: block;
		margin-block: 0.3rem 0.35rem;
		color: #aebcbc;
		font-size: 0.86rem;
		overflow: hidden;
		text-overflow: ellipsis;
		white-space: nowrap;
	}
	.screen :global(.times) {
		font:
			0.71rem/1.1 ui-monospace,
			monospace;
		letter-spacing: 0.07em;
	}
	.bay {
		grid-area: bay;
		position: relative;
		display: grid;
		place-items: center;
		min-width: 0;
		min-height: 0;
		container-type: size;
	}
	.wheel-well {
		width: min(89cqw, calc(100cqh - 1.45rem), 21rem);
		border-radius: 50%;
		aspect-ratio: 1;
		--rotary-size: 100%;
		border: 1px solid #151c20;
		background: var(--well);
		box-shadow:
			0 7px 15px #0005,
			inset 0 0 8px #000b,
			0 1px 2px #ffffff64;
		transform: translateY(-0.53rem);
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
	.calibration {
		position: absolute;
		inset: auto 0 0;
		justify-content: center;
		color: var(--face-muted);
		pointer-events: none;
	}
	.media-window {
		display: grid;
		align-content: stretch;
		width: 100%;
		height: 100%;
		min-height: 0;
		overflow: auto;
		border: 1px solid var(--key-seam);
		border-radius: 0.75rem;
		background: #172123;
		color: #ecf1eb;
		--bg: #172123;
		--text: #ecf1eb;
		--muted: #b8c9c8;
		box-shadow: inset 0 2px 8px #000b;
	}
	.mechanism-assembly {
		display: grid;
		justify-items: center;
		gap: 0.85rem;
		width: min(100%, calc((100cqh - 62px) * 1.66), 23rem);
	}
	.turntable-assembly {
		position: relative;
		width: min(100%, 100cqh, 28rem);
	}
	.cue-dial {
		position: absolute;
		inset: auto 0.3rem 0.25rem auto;
	}
	.cue-dial .seek-controls > span {
		display: none;
	}
	.seek-controls {
		color: var(--face-muted);
		--rotary-size: 44px;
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
	.transport,
	.utility {
		display: grid;
		min-width: 0;
		align-items: stretch;
	}
	.transport {
		grid-area: transport;
		grid-template-columns: 1fr 1fr 1.36fr 1fr 1fr;
		gap: 0.3rem;
		padding: 0.32rem;
		border: 1px solid #161f24;
		border-radius: 0.78rem;
		background: var(--key-seam);
		box-shadow:
			inset 0 1px 4px #000b,
			0 1px 2px #fff5;
	}
	.transport :global(button) {
		display: grid;
		place-items: center;
		box-sizing: border-box;
		width: 100%;
		min-width: 0;
		height: clamp(44px, 8.3dvh, 62px);
		min-height: 44px;
		aspect-ratio: auto;
		padding: 0 0 0.16rem;
		border: 1px solid var(--edge-line);
		border-radius: 0.42rem;
		color: var(--face-ink);
		background: linear-gradient(var(--key-top), var(--key-bottom));
		box-shadow:
			inset 0 1px #ffffff36,
			inset 0 -4px 0 #0003,
			0 2px #000a;
		transition:
			transform 90ms,
			box-shadow 90ms;
	}
	.transport :global(.play) {
		position: relative;
	}
	.transport :global(.play)::after {
		content: '';
		position: absolute;
		top: 0.36rem;
		right: 0.38rem;
		width: 4px;
		height: 4px;
		border-radius: 50%;
		background: #798485;
	}
	.transport :global(.play[data-playing='true'])::after {
		background: var(--light);
		box-shadow: 0 0 6px var(--light);
	}
	.transport :global([aria-pressed='true']) {
		box-shadow:
			inset 0 0 0 2px #ff9e6475,
			inset 0 -4px #0004;
	}
	.transport :global(button:active),
	.utility :global(button:active) {
		transform: translateY(2px);
		box-shadow: inset 0 2px 4px #0005;
	}
	.utility {
		grid-area: utility;
		grid-auto-flow: column;
		grid-auto-columns: minmax(0, 1fr);
		border-block-start: 1px solid var(--edge-line);
	}
	.utility :global(button.player-control),
	.utility :global(button.icon-button) {
		display: grid;
		width: 100%;
		min-width: 0;
		height: 44px;
		aspect-ratio: auto;
		place-items: center;
		border-radius: 0.4rem;
		color: var(--face-ink);
	}
	.utility :global(button[aria-pressed='true']) {
		background: #0003;
	}
	@media (orientation: landscape) and (max-height: 560px) {
		.deck {
			grid-template:
				'bay screen' minmax(0, 1fr)
				'bay transport' auto
				'bay utility' auto / minmax(0, 1fr) minmax(0, 1fr);
			gap: 0.52rem;
		}
		.screen {
			align-self: stretch;
			display: grid;
			align-content: center;
		}
	}
	@media (max-height: 630px) {
		.deck {
			--spacing: 0.37rem;
			padding: 0.56rem;
			border-radius: 0.8rem;
		}
	}
	.deck.listening-room {
		--face-ink: var(--text);
		--face-muted: var(--muted);
		--light: var(--dn-action);
		--accent: var(--dn-action);
		--edge-line: var(--dn-edge);
		grid-template: 'toolbar' auto 'bay' minmax(0, 1fr) 'tray' auto / minmax(0, 1fr);
		border: 0;
		background: transparent;
		box-shadow: none;
		padding: clamp(0.45rem, 2vw, 0.85rem);
	}
	.turntable-toolbar {
		grid-area: toolbar;
		display: flex;
		align-items: center;
		justify-content: space-between;
		padding-inline-end: 0.8rem;
	}
	.turntable-toolbar .eject {
		color: var(--face-ink);
	}
	.turntable-toolbar .status {
		color: var(--face-muted);
	}
	.turntable-tray {
		grid-area: tray;
		min-width: 0;
		display: grid;
		grid-template-columns: minmax(0, 1fr);
		gap: 0.2rem;
		padding: 0.45rem clamp(0.55rem, 2vw, 0.95rem) 0.2rem;
		border-radius: 0.95rem;
		border: 1px solid var(--edge-line);
		background: color-mix(in oklab, var(--surface) 80%, var(--bg));
		box-shadow: inset 0 1px 0 color-mix(in oklab, var(--text) 7%, transparent);
	}
	.turntable-tray .screen {
		grid-area: auto;
		padding: 0;
		border: 0;
		border-radius: 0;
		background: none;
		box-shadow: none;
		color: var(--face-ink);
	}
	.turntable-tray :global(.deck-song) {
		color: var(--dn-title);
	}
	.turntable-tray :global(.deck-credit) {
		color: var(--face-muted);
	}
	.turntable-tray .transport,
	.turntable-tray .utility {
		grid-area: auto;
		background: none;
		box-shadow: none;
	}
	.turntable-tray .transport {
		align-items: center;
		padding: 0;
		border: 0;
	}
	.turntable-tray .transport :global(button) {
		height: clamp(44px, 7dvh, 56px);
		padding: 0;
		border: 0;
		border-radius: 0.55rem;
		background: none;
		box-shadow: none;
	}
	.turntable-tray .transport :global(.play) {
		border-radius: 999px;
		color: var(--dn-action-content);
		background: var(--dn-action);
		box-shadow:
			inset 0 1px 0 #ffffff42,
			inset 0 -2px 0 #0003;
	}
	.turntable-tray .transport :global(.play)::after {
		display: none;
	}
	.turntable-tray .transport :global(button[aria-pressed='true']) {
		color: var(--light);
	}
	.turntable-tray .utility {
		border-block-start-color: color-mix(in oklab, var(--edge-line) 60%, transparent);
	}
	@media (orientation: landscape) and (max-height: 560px) {
		.deck.listening-room {
			grid-template:
				'bay toolbar' auto
				'bay tray' minmax(0, 1fr) / minmax(0, 1fr) minmax(0, 1fr);
		}
		.turntable-tray {
			align-self: center;
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.transport :global(button) {
			transition: none;
		}
		.reel span {
			animation: none;
		}
	}
</style>
