<script lang="ts">
	import type { Section } from '../boards/layout';
	import type { Snippet } from 'svelte';
	import { tr } from '../i18n';
	import { readArtworkPalette } from './artworkPalette';

	let {
		playing,
		recordCoverage = 'label',
		spinArtwork = true,
		recordSpeed = 'lp',
		position,
		duration,
		ontoggle,
		children
	}: {
		playing: boolean;
		recordCoverage?: Section['recordCoverage'];
		spinArtwork?: boolean;
		recordSpeed?: Section['recordSpeed'];
		position: number;
		duration: number;
		ontoggle?: () => void;
		children: Snippet<[(image: HTMLImageElement) => void]>;
	} = $props();
	let tint = $state<string>();
	const progress = $derived(duration > 0 ? Math.max(0, Math.min(1, position / duration)) : 0);
	// These angles place the stylus at the lead-in and run-out of this platter.
	const armAngle = $derived(9 + progress * 19);
</script>

<div class="turntable" class:playing style:--record-tint={tint} style:--turn-period={recordSpeed === 'single' ? (60 / 45) + 's' : '1.8s'}>
	<div class="stage" style:--arm-angle={armAngle + 'deg'}>
		<div class="platter">
			<div class="vinyl" class:playing class:stationary={!spinArtwork} data-coverage={recordCoverage} data-part="turntable-vinyl">
				<div class="sleeve">
					{@render children((image) => (tint = readArtworkPalette(image)?.accent))}
				</div>
			</div>
			<span class="sheen" aria-hidden="true"></span>
			<span class="spindle" aria-hidden="true"></span>
		</div>
		<span class="pivot" aria-hidden="true"></span>
		<button
			type="button"
			class="arm"
			data-part="turntable-arm"
			aria-label={playing
				? tr('Pause using tonearm', 'トーンアームで一時停止')
				: tr('Play using tonearm', 'トーンアームで再生')}
			disabled={!ontoggle}
			onclick={ontoggle}
		>
			<span class="arm-face" aria-hidden="true">
				<span class="counterweight"></span>
				<span class="shaft"></span>
				<span class="cartridge"></span>
			</span>
		</button>
		<span class="power" class:playing aria-hidden="true"></span>
	</div>
</div>

<style>
	.turntable {
		display: grid;
		grid-template-rows: minmax(0, 1fr);
		position: relative;
		width: 100%;
		aspect-ratio: 1;
		isolation: isolate;
		border-radius: 1rem;
		background: linear-gradient(
			145deg,
			color-mix(in oklab, var(--body-top) 28%, transparent),
			transparent 70%
		);
	}
	.stage {
		position: relative;
		container-type: size;
	}
	.turntable::before {
		content: '';
		position: absolute;
		z-index: -1;
		inset: -4% 0 -4% -5%;
		background: radial-gradient(
			circle at 46% 54%,
			color-mix(in oklab, var(--record-tint, var(--light)) 46%, transparent),
			transparent 69%
		);
		opacity: 0.35;
		transition: opacity 600ms ease;
		pointer-events: none;
	}
	.turntable.playing::before {
		opacity: 1;
	}
	.platter {
		position: absolute;
		display: grid;
		place-items: center;
		top: 50%;
		left: 45%;
		width: min(88cqw, 92cqh);
		aspect-ratio: 1;
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background:
			radial-gradient(closest-side, #181b17 87%, transparent 88% 95%, #23271f 96%),
			repeating-conic-gradient(
				#575e50 0deg 0.55deg, #272c25 0.7deg 3deg
			);
		box-shadow:
			0 0 0 1px #0a0c0b,
			0 8px 20px #0009,
			inset 0 0 0 1px #ffffff26;
	}
	.vinyl {
		position: relative;
		width: 87%;
		aspect-ratio: 1;
		border: 1px solid #17191a;
		border-radius: 50%;
		overflow: hidden;
		background: radial-gradient(circle, #171a18, #2a2d2b 62%, #181a19 96%, #292c2a);
		box-shadow: inset 0 0 0 2px #2e3032;
		animation: spin var(--turn-period) linear infinite paused;
	}
	.vinyl.stationary {
		animation: none;
	}
	.vinyl.stationary::after {
		animation: spin var(--turn-period) linear infinite paused;
	}
	.vinyl.playing, .vinyl.stationary.playing::after {
		animation-play-state: running;
	}
	.sleeve {
		position: absolute;
		inset: 2%;
		border-radius: inherit;
		overflow: hidden;
	}
	.vinyl[data-coverage='label'] .sleeve {
		inset: 27%;
		box-shadow: 0 0 0 1px #171919;
	}
	.sleeve :global(.cover),
	.sleeve :global(img) {
		width: 100%;
		height: 100%;
		border-radius: inherit;
		object-fit: cover;
	}
	.vinyl::after {
		content: '';
		position: absolute;
		inset: 0;
		border-radius: inherit;
		background:
			radial-gradient(ellipse 3% 0.35% at 47% 75%, #a0a7a45c, transparent),
			radial-gradient(circle, transparent 0 26%, #15171866 29%, #15171899 95%, #151718 100%),
			repeating-radial-gradient(circle closest-side, transparent 0 1.35%, #90998838 1.5% 1.9%, #06080566 2% 2.65%);
		mask-image: radial-gradient(circle closest-side, transparent 46%, black 47%);
		box-shadow: inset 0 0 0 2px #2e3032;
		pointer-events: none;
	}
	.sheen {
		position: absolute;
		inset: 6.5%;
		border-radius: 50%;
		background: conic-gradient(
			from 16deg,
			transparent,
			#f3f5ef28 9%,
			transparent 18% 51%,
			#f3f5ef1c 62%,
			transparent 72%
		);
		mask-image: radial-gradient(circle closest-side, transparent 46%, black 47%);
		pointer-events: none;
	}
	.spindle {
		position: absolute;
		width: 2.8%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: radial-gradient(circle at 40% 35%, #edf2ed, #777f75 46%, #242923 78%);
		outline: 1px solid #141a1699;
		outline-offset: 0.9cqw;
		box-shadow:
			0 1px 2px #0009,
			inset 0 0 0 1px #444f50;
	}
	.spindle::before {
		content: '';
		position: absolute;
		inset: -110%;
		border-radius: 50%;
		border: 1px solid #131a1455;
		outline: 1px solid #131a143b;
		outline-offset: 0.65cqw;
	}
	.pivot {
		position: absolute;
		top: 11%;
		left: 91%;
		width: 9%;
		aspect-ratio: 1;
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background:
			radial-gradient(circle, #141714 0 53%, #383d36 56% 88%, #1c211d 91%);
		box-shadow:
			0 0 0 1px #161b1d,
			0 3px 6px #0008;
	}
	.arm {
		position: absolute;
		top: 11%;
		left: 91%;
		width: max(10%, min(44px, 15cqw));
		min-height: 0;
		height: 55%;
		padding: 0;
		border: 0;
		border-radius: 0.5rem;
		background: transparent;
		box-shadow: none;
		cursor: pointer;
		transform: translateX(-50%) rotate(var(--arm-angle));
		transform-origin: center top;
		transition: transform 360ms linear;
	}
	.arm-face {
		position: absolute;
		inset: 0 auto 0 50%;
		width: 6cqw;
		transform: translateX(-50%);
		pointer-events: none;
	}
	.counterweight {
		position: absolute;
		inset: -18% 8% auto;
		height: 14%;
		border-radius: 25%;
		background:
			linear-gradient(120deg, #454b43, #292e29);
		border: 1px solid #666d61;
		box-shadow: 1px 3px 5px #0008;
	}
	.shaft {
		position: absolute;
		inset: 0 39% 17%;
		border-radius: 0 0 40% 40%;
		background: linear-gradient(90deg, #525f65, #dae2df 44%, #849092 72%, #30393d);
		box-shadow: 1px 2px 4px #000b;
	}
	.arm-face::after {
		content: '';
		position: absolute;
		left: 50%;
		top: 0;
		width: 51%;
		aspect-ratio: 1;
		transform: translate(-50%, -50%);
		border-radius: 50%;
		background: var(--dn-action, #b5e969);
		box-shadow: 0 0 0 1px #1c211a;
	}
	.shaft::after {
		content: '';
		position: absolute;
		top: 99%;
		left: 0;
		width: 100%;
		height: 18%;
		background: inherit;
		transform-origin: top center;
		transform: rotate(22deg);
	}
	.cartridge {
		position: absolute;
		inset: auto 58% 0 -34%;
		height: 13%;
		border-radius: 24% 24% 13% 13%;
		transform: rotate(22deg);
		border: 1px solid #222b2f;
		background: linear-gradient(110deg, #343a34, #161a17 65%);
		outline: 1px solid #666d64;
		box-shadow: 1px 4px 4px #0008;
	}
	.cartridge::before {
		content: '';
		position: absolute;
		left: 85%;
		top: 29%;
		width: 110%;
		height: 24%;
		border-bottom: max(1px, .48cqw) solid #c6ced0;
		border-right: max(1px, .48cqw) solid #a1adb1;
		border-radius: 0 0 65% 0;
		transform: rotate(-14deg);
		filter: drop-shadow(0 1px 1px #15191b);
	}
	.cartridge::after {
		content: '';
		position: absolute;
		inset: auto 28% -1px;
		height: 12%;
		background: #dca070;
	}
	.power {
		position: absolute;
		left: 4.5%;
		bottom: 5.5%;
		width: 1.3%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: #687274;
		box-shadow: 0 0 0 1px #171f22;
	}
	.power.playing {
		background: var(--dn-action, var(--light));
		box-shadow: 0 0 6px var(--dn-action, var(--light));
	}
	@keyframes spin {
		to {
			transform: rotate(1turn);
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.vinyl, .vinyl.stationary::after {
			animation: none;
		}
		.arm,
		.turntable::before {
			transition: none;
		}
	}
</style>
