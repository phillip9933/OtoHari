<script lang="ts">
	import type { Snippet } from 'svelte';
	import { tr } from '../i18n';
	import compactDiscLogo from './compact-disc-digital-audio.svg';
	import type { MediaLabel } from './layout';
	import type { Section } from '../boards/layout';

	const aperture = $props.id();
	// The glass follows the lower arc of a full circle. The shoulders meet the
	// flat edge at 15% of the diameter, without moving the spindle or the disc.
	const windowPath = 'M.2 .15 H.8 Q.8625 .15 .9 .2 A.5 .5 0 1 1 .1 .2 Q.1375 .15 .2 .15 Z';

	let {
		label,
		design = 'clear',
		title,
		artist,
		playing,
		spinArtwork = true,
		ontoggle,
		immerse = false,
		children
	}: {
		label: MediaLabel;
		design?: Section['cdDesign'];
		title: string;
		artist: string;
		playing: boolean;
		spinArtwork?: boolean;
		ontoggle?: () => void;
		immerse?: boolean;
		children: Snippet;
	} = $props();
</script>

<div class="chassis" class:playing class:immerse data-cd-design={design} aria-hidden={design === 'portable' ? undefined : true}>
	<div class="lid">
		{#if design === 'portable'}
			<svg class="window-trim" viewBox="0 0 1 1" aria-hidden="true">
				<defs>
					<clipPath id={aperture} clipPathUnits="objectBoundingBox">
						<path d={windowPath} />
					</clipPath>
				</defs>
				<path d={windowPath} fill="#091014" stroke="#ffffff42" stroke-width=".023" />
				<path d={windowPath} fill="none" stroke="#0b0f11" stroke-width=".014" />
			</svg>
		{/if}
		<div class="well" style:clip-path={design === 'portable' ? 'url(#' + aperture + ')' : undefined}>
			<div class="disc" class:stationary={!spinArtwork} data-part="cd-disc" data-label={label} aria-hidden="true">
				{#if label === 'artwork'}
					<div class="print">{@render children()}</div>
				{/if}
				<div class="text"><strong>{title}</strong><small>{artist}</small></div>
			</div>
			<span class="hub" aria-hidden="true"></span>
			{#if design === 'portable'}
				<button
					type="button"
					class="disc-toggle"
					aria-label={playing ? tr('Pause using CD', 'CDで一時停止') : tr('Play using CD', 'CDで再生')}
					disabled={!ontoggle}
					onclick={ontoggle}
				></button>
			{/if}
		</div>
		{#if design === 'portable'}
			<span class="portable-mark" aria-hidden="true">オトハリ</span>
			<img class="compact-disc-mark" data-part="compact-disc-mark" src={compactDiscLogo} alt="" />
		{/if}
		<span class="hinge left"></span><span class="hinge right"></span>
		<span class="lid-catch"></span>
	</div>
	<div class="panel"><span class="vents"></span><span class="indicator"></span></div>
</div>

<style>
	.chassis {
		display: grid;
		grid-template-columns: minmax(0, 1fr) 8%;
		gap: 3%;
		width: min(95%, 22rem);
		width: min(96cqw, 99cqh);
		padding: 4%;
		padding: min(3.5cqw, 3.5cqh);
		border: 1px solid var(--deck-trim);
		border-radius: 1.15rem 0.6rem 0.6rem 1.15rem;
		background:
			repeating-linear-gradient(0deg, transparent 0 1px, #ffffff12 2px, transparent 3px),
			var(--deck-texture, linear-gradient(145deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			0 4px 12px #0007,
			inset 0 1px 2px #fffa,
			inset 0 -4px 8px #0006;
	}
	.lid {
		position: relative;
		display: grid;
		place-items: center;
		aspect-ratio: 1;
		padding: 11%;
		border: 1px solid #7996a8a8;
		border-radius: 46% 46% 44% 44%;
		background: linear-gradient(142deg, #6b8392, #203543 35%, #182937 70%, #466273);
		box-shadow:
			0 0 0 2px #111820,
			inset 0 0 12px #0009,
			0 3px 5px #0008;
	}
	.chassis.immerse {
		width: min(98cqw, 113cqh);
		grid-template-columns: minmax(0, 1fr);
		padding: 2.6%;
		border: 1px solid #908b7e;
		border-radius: 1.15rem 1.15rem 0.7rem 0.7rem;
		background:
			repeating-linear-gradient(0deg, #ffffff0b 0 1px, transparent 1px 3px),
			var(--deck-texture, linear-gradient(135deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			inset 0 1px 1px #fffb,
			inset 0 -3px 4px #0005,
			0 4px 8px #0008;
	}
	.immerse .lid {
		padding: 8.5%;
		border-radius: 0.8rem 0.8rem 0.45rem 0.45rem;
		border-color: #8f8e86;
		background:
			linear-gradient(130deg, #ffffff5c, transparent 32%, #ffffff16 70%, #6e665825),
			linear-gradient(135deg, #d3d0c5, #b9b8af 55%, #d8d6ca);
		box-shadow:
			0 0 0 1px #4f514b,
			inset 0 1px 1px #fffe,
			inset 0 -3px 6px #3c393344,
			0 3px 5px #0008;
	}
	.immerse .lid::before {
		content: '';
		position: absolute;
		inset: 3%;
		background:
			radial-gradient(circle closest-side, #1b2f37 54%, #d9dfe1 64%, transparent 95%) 0 0 / 6px 6px
				no-repeat,
			radial-gradient(circle closest-side, #1b2f37 54%, #d9dfe1 64%, transparent 95%) 100% 0 / 6px
				6px no-repeat,
			radial-gradient(circle closest-side, #1b2f37 54%, #d9dfe1 64%, transparent 95%) 0 100% / 6px
				6px no-repeat,
			radial-gradient(circle closest-side, #1b2f37 54%, #d9dfe1 64%, transparent 95%) 100% 100% /
				6px 6px no-repeat;
	}
	.immerse .panel {
		display: none;
	}
	.immerse .print {
		inset: 35%;
		box-shadow:
			0 0 0 1px #f4f4ec,
			0 0 0 2px #59656899;
	}
	.immerse .well {
		background: #a1a6a1;
		box-shadow:
			0 0 0 4px #939890,
			0 0 0 5px #eeeae0,
			0 1px 4px 6px #242b2a55;
	}
	.immerse .disc {
		background:
			repeating-radial-gradient(circle closest-side, #1c3c470e 0 1px, transparent 1px 4px),
			conic-gradient(from 10deg, #fffcf5, #d1dde0 16%, #c6e4df 21%, #fff5d9 24%, #eadbdf 28%, #faf7eb 42%, #d5dee3 68%, #e1d5da 72%, #f7edcb 75%, #c7e5df 78%, #fffcf5);
		box-shadow:
			inset 0 0 0 1px #fbfaf2,
			inset 0 0 0 3px #7e8e8f,
			inset 0 0 0 4px #e8e7df;
	}
	.immerse .text {
		inset: 69% 13% auto;
		color: #262d2d;
		font-size: clamp(0.53rem, 3.6cqw, 0.9rem);
		text-shadow: 0 1px #fff9;
	}
	.immerse .hub {
		width: 11%;
		background: radial-gradient(
			circle at 40% 37%,
			#9fa8a4 0 8%,
			#343e3d 12% 48%,
			#182121 52% 68%,
			#9caaa8 72%
		);
		box-shadow:
			0 0 0 2px #dce1db,
			0 0 0 5px #9ba7a194;
	}
	.hinge,
	.lid-catch {
		display: none;
	}
	.immerse .hinge {
		display: block;
		position: absolute;
		top: -1.5%;
		width: 7%;
		height: 2.4%;
		border-radius: 1px 1px 3px 3px;
		background: linear-gradient(#373a39, #141b1b 60%, #6e716b);
		box-shadow: 0 1px 1px #fff9;
	}
	.hinge.left {
		left: 19%;
	}
	.hinge.right {
		right: 19%;
	}
	.immerse .lid-catch {
		display: block;
		position: absolute;
		bottom: 1.4%;
		left: 44%;
		width: 12%;
		height: 1%;
		border-radius: 999px;
		background: #61645d;
		box-shadow: 0 1px #eee9dc;
	}
	.lid::after {
		content: '';
		position: absolute;
		inset: 0;
		border-radius: inherit;
		background: linear-gradient(
			150deg,
			#f0f9ff3b,
			#f0f9ff10 32%,
			transparent 33% 76%,
			#d4f0ff2a 77%,
			transparent
		);
		pointer-events: none;
	}
	.well {
		position: relative;
		display: grid;
		place-items: center;
		width: 100%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: #0b1620;
		box-shadow:
			0 0 0 3px #111d26,
			0 0 0 4px #8fa1a87a,
			0 0 7px 2px #000c;
	}
	.disc {
		position: relative;
		width: 100%;
		aspect-ratio: 1;
		border-radius: 50%;
		overflow: hidden;
		background:
			repeating-radial-gradient(circle closest-side, #fff0 0 2%, #384f6519 2.2% 2.8%, #fff0 3%),
			conic-gradient(
				from 30deg,
				#b2c6d4,
				#e2f1f8 18%,
				#aac2e6 29%,
				#e7cec9 39%,
				#dbdfc0 46%,
				#c1ccd7 65%,
				#e4f2f6 79%,
				#a7cccd 91%,
				#b2c6d4
			);
		box-shadow:
			inset 0 0 0 1px #f4fbff,
			inset 0 0 4px #162b44;
		animation: spin-disc 2.2s linear infinite paused;
	}
	.playing .disc:not(.stationary) {
		animation-play-state: running;
	}
	.print {
		position: absolute;
		inset: 10%;
		border-radius: 50%;
		overflow: hidden;
		box-shadow: 0 0 0 1px #6a818d;
	}
	.print :global(.cover) {
		width: 100%;
		height: 100%;
		border-radius: inherit;
	}
	.text {
		position: absolute;
		inset: 66% 13% auto;
		text-align: center;
		color: #132833;
		font-size: 0.75rem;
		font-size: clamp(0.46rem, 3.4cqw, 0.9rem);
		line-height: 1.15;
	}
	.disc[data-label='artwork'] .text {
		display: none;
	}
	.immerse .disc[data-label='artwork'] .text {
		display: block;
	}
	.text > * {
		display: block;
		overflow: hidden;
		white-space: nowrap;
		text-overflow: ellipsis;
	}
	.text small {
		font-size: 0.75em;
	}
	.disc-toggle {
		position: absolute;
		z-index: 1;
		top: 0;
		left: 0;
		width: 100%;
		height: 100%;
		min-width: 0;
		min-height: 0;
		padding: 0;
		border: 0;
		border-radius: 50%;
		background: transparent;
		box-shadow: none;
		cursor: pointer;
	}
	.disc-toggle:focus-visible {
		outline: 2px solid var(--dn-focus, var(--accent));
		outline-offset: -3px;
	}
	.hub {
		position: absolute;
		width: 15%;
		aspect-ratio: 1;
		border-radius: 50%;
		background:
			radial-gradient(circle at 43% 43%, #dce8eb 0 9%, #1c2a34 12% 48%, transparent 53%),
			conic-gradient(#e2e9ec, #71828d, #c1ced6, #748c9d, #e2e9ec);
		box-shadow:
			0 0 0 1px #60727c,
			0 0 0 4px #c3d2d6ad;
	}
	.panel {
		display: grid;
		grid-template-rows: 1fr auto;
		place-items: center;
		gap: 12%;
		padding: 35% 0;
		border-radius: 3px;
		background: #19232b;
		box-shadow:
			inset 0 0 0 1px #88a0ab78,
			inset 0 0 4px #0009;
	}
	.vents {
		width: 48%;
		height: 95%;
		background: repeating-linear-gradient(#7e9298a1 0 1px, transparent 1px 4px);
	}
	.indicator {
		width: 38%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: #80949a;
	}
	.playing .indicator {
		background: var(--light);
		box-shadow: 0 0 5px var(--light);
	}
	.chassis[data-cd-design='portable'] {
		width: min(98cqw, 112cqh);
		grid-template-columns: minmax(0, 1fr);
		padding: 1.5%;
		border-radius: 14% 14% 18% 18%;
		border: 1px solid #101616;
		background: linear-gradient(150deg, var(--deck-trim), var(--body-bottom) 42%, #151c1a);
		box-shadow:
			inset 0 1px 2px #ffffff8f,
			inset 0 -5px 8px #000a,
			0 4px 10px #000a;
	}
	.chassis[data-cd-design='portable'] .panel,
	.chassis[data-cd-design='portable'] .hinge,
	.chassis[data-cd-design='portable'] .lid-catch {
		display: none;
	}
	.chassis.immerse[data-cd-design='portable'] {
		width: min(100%, 104cqh);
		padding: 0;
		border: 0;
		box-shadow: none;
		background: none;
	}
	.chassis[data-cd-design='portable'] .lid {
		width: 100%;
		aspect-ratio: 1 / 0.96;
		padding: 0;
		border: 0;
		background: none;
		box-shadow: none;
	}
	.chassis[data-cd-design='portable'] .lid::before,
	.chassis[data-cd-design='portable'] .lid::after {
		display: none;
	}
	.window-trim,
	.chassis[data-cd-design='portable'] .well {
		position: absolute;
		left: 7%;
		bottom: 4%;
		width: 86%;
		height: auto;
		aspect-ratio: 1;
		overflow: visible;
		pointer-events: none;
	}
	.chassis[data-cd-design='portable'] .well {
		border-radius: 0;
		background: #0b1013;
		box-shadow: none;
		pointer-events: auto;
	}
	.chassis[data-cd-design='portable'] .well::after {
		content: '';
		position: absolute;
		top: 15%;
		bottom: 0;
		width: 100%;
		background:
			linear-gradient(#040a12a3, transparent 6%),
			radial-gradient(circle closest-side at 50% 41%, transparent 88%, #131b2330 110%, #050809a3 122%),
			linear-gradient(127deg, #dfedff38, #e5f2ff10 32%, transparent 32.3% 72%, #d7eaff14);
		pointer-events: none;
	}
	.chassis[data-cd-design='portable'] .disc {
		width: 96%;
		max-width: none;
		background:
			repeating-radial-gradient(circle closest-side, transparent 0 2px, #33444615 2.5px 3px),
			conic-gradient(from 16deg, #9eb0b7, #f3f0e3 9%, #adbfcb 19%, #97bbbe 22%, #e0ded0 24%, #dabacc 26%, #9da8bd 30%, #edf3ef 43%, #a4b5c2 54%, #d9e3dc 65%, #b2b0c6 69%, #d9b5b2 71%, #eae1bd 73%, #99c5c3 76%, #a5b0be 79%, #f2f1e9 91%, #9eb0b7);
		box-shadow: inset 0 0 0 2px #e9f3f1, inset 0 0 0 4px #485859, inset 0 0 10px #0007;
	}
	.chassis.immerse[data-cd-design='portable'] .print {
		inset: 28%;
		box-shadow: 0 0 0 1px #e8e9d7, 0 0 0 3px #34434a66, 0 0 0 5px #ffffff52;
	}
	.chassis[data-cd-design='portable'] .disc[data-label] .text {
		display: none;
	}
	.portable-mark,
	.compact-disc-mark {
		position: absolute;
		left: 50%;
		transform: translateX(-50%);
		pointer-events: none;
	}
	.portable-mark {
		top: 2.5%;
		font: 800 0.9rem/1 system-ui, sans-serif;
		font-size: min(4.6cqw, 4.8cqh);
		letter-spacing: 0.1em;
		color: #e9dcae;
		text-shadow: 0 1px 2px #000b;
	}
	.compact-disc-mark {
		top: 9.5%;
		width: 11.5%;
		height: 7.5%;
		object-fit: contain;
		opacity: 0.9;
		filter: drop-shadow(0 1px 1px #0009);
	}
	@supports not (aspect-ratio: 1) {
		.chassis[data-cd-design='portable'] .lid { padding-top: 96%; }
		.chassis[data-cd-design='portable'] .well { height: 89.58%; }
		.chassis[data-cd-design='portable'] .disc { height: 96%; }
		.chassis[data-cd-design='portable'] .hub { height: 11%; }
	}
	@keyframes spin-disc {
		to {
			transform: rotate(1turn);
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.disc {
			animation: none;
		}
	}
</style>
