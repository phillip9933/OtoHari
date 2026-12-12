<script lang="ts">
	import type { Section } from '../boards/layout';
	import type { Snippet } from 'svelte';
	import { tr } from '../i18n';
	import { defaultRecordRpm } from './layout';
	import { readArtworkPalette } from './artworkPalette';

	let {
		playing,
		deckDesign = 'classic',
		cropped = false,
		armDesign = 'classic',
		recordCoverage = 'label',
		spinArtwork = true,
		recordSpeed = defaultRecordRpm,
		position,
		duration,
		ontoggle,
		children
	}: {
		playing: boolean;
		deckDesign?: Section['deckDesign'];
		cropped?: boolean;
		armDesign?: Section['armDesign'];
		recordCoverage?: Section['recordCoverage'];
		spinArtwork?: boolean;
		recordSpeed?: Section['recordSpeed'];
		position: number;
		duration: number;
		ontoggle?: () => void;
		children: Snippet<[(image: HTMLImageElement) => void]>;
	} = $props();
	const rpm = $derived(recordSpeed === 'ludicrous' ? 180 : recordSpeed);
	let tint = $state<string>();
	const progress = $derived(duration > 0 ? Math.max(0, Math.min(1, position / duration)) : 0);
	// The stylus is under the center of each cartridge. At the end of the sweep
	// it sits at 47% of the vinyl radius, just outside the label edge at 46%.
	const travel = $derived(armDesign === 'listening-room' ? [9, 30.5] : [16, 32.8]);
	const armAngle = $derived(travel[0] + progress * (travel[1] - travel[0]));
</script>

<div class="turntable" data-deck={deckDesign} data-arm={armDesign} class:playing class:cropped style:--record-tint={tint} style:--turn-period={(60 / rpm) + 's'}>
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
		inset: -4%;
		background: radial-gradient(
			circle at center,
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
		left: 50%;
		width: min(88cqw, 92cqh);
		aspect-ratio: 1;
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background:
			radial-gradient(circle, #151715 65%, transparent 69%),
			repeating-conic-gradient(
				color-mix(in oklab, var(--jog-light) 45%, #1e211f) 0 0.45deg,
				var(--jog-dark) 0.5deg 2.4deg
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
			repeating-radial-gradient(circle, transparent 0 7%, #080b0966 7.3% 8%, transparent 8.4% 13%);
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
		background: conic-gradient(#bfc9c9, #667171, #e0e9e6, #798681, #bfc9c9);
		box-shadow:
			0 1px 2px #0009,
			inset 0 0 0 1px #444f50;
	}
	.pivot, .arm {
		position: absolute;
		top: 13%;
		left: 95%;
	}
	.pivot {
		width: 9%;
		aspect-ratio: 1;
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background:
			radial-gradient(circle, transparent 0 43%, #22292c 45% 51%, transparent 55%),
			conic-gradient(#b9c4c6, #626c70, #a9b5b8, #4a5358, #b9c4c6);
		box-shadow:
			0 0 0 1px #161b1d,
			0 3px 6px #0008;
	}
	.arm {
		width: max(10%, min(44px, 15cqw));
		min-height: 0;
		height: 57%;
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
		inset: -10% 6% auto;
		height: 14%;
		border-radius: 25%;
		background:
			repeating-linear-gradient(90deg, #0005 0 1px, transparent 1px 2px),
			linear-gradient(180deg, #606c70, #acb8b8 36%, #40484b 72%, #1c2325);
		box-shadow: 1px 3px 5px #0008;
	}
	.shaft {
		position: absolute;
		inset: 3% 37% 8%;
		border-radius: 0 0 40% 40%;
		background: linear-gradient(90deg, #525f65, #dae2df 44%, #849092 72%, #30393d);
		box-shadow: 1px 2px 4px #000b;
	}
	.cartridge {
		position: absolute;
		inset: auto 12% 1%;
		height: 13%;
		border-radius: 24% 24% 13% 13%;
		transform: rotate(-11deg);
		border: 1px solid #222b2f;
		background: linear-gradient(90deg, #1d2428, #576265 30%, #394349 58%, #222b31);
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
		background: var(--light);
		box-shadow: 0 0 6px var(--light);
	}
	[data-deck='listening-room'] .platter {
		background:
			radial-gradient(closest-side, #181b17 87%, transparent 88% 95%, #23271f 96%),
			repeating-conic-gradient(
				#575e50 0deg 0.55deg, #272c25 0.7deg 3deg
			);
	}
	[data-deck='listening-room'] .vinyl::after {
		background:
			radial-gradient(ellipse 3% 0.35% at 47% 75%, #a0a7a45c, transparent),
			radial-gradient(circle, transparent 0 26%, #15171866 29%, #15171899 95%, #151718 100%),
			repeating-radial-gradient(circle closest-side, transparent 0 1.35%, #90998838 1.5% 1.9%, #06080566 2% 2.65%);
	}
	[data-deck='listening-room'] .spindle {
		background: radial-gradient(circle at 40% 35%, #edf2ed, #777f75 46%, #242923 78%);
		outline: 1px solid #141a1699;
		outline-offset: 0.9cqw;
	}
	[data-deck='listening-room'] .spindle::before {
		content: '';
		position: absolute;
		inset: -110%;
		border-radius: 50%;
		border: 1px solid #131a1455;
		outline: 1px solid #131a143b;
		outline-offset: 0.65cqw;
	}
	[data-arm='listening-room'] :is(.pivot, .arm) {
		top: 11%;
		left: 96%;
	}
	[data-arm='listening-room'] .pivot {
		background:
			radial-gradient(circle, #141714 0 53%, #383d36 56% 88%, #1c211d 91%);
	}
	[data-arm='listening-room'] .arm {
		height: 55%;
	}
	[data-arm='listening-room'] .counterweight {
		inset: -12% 8% auto;
		background:
			linear-gradient(120deg, #454b43, #292e29);
		border: 1px solid #666d61;
	}
	[data-arm='listening-room'] .shaft {
		inset: 0 39% 17%;
	}
	[data-arm='listening-room'] .arm-face::after {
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
	[data-arm='listening-room'] .shaft::after {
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
	[data-arm='listening-room'] .cartridge {
		inset: auto 58% 0 -34%;
		transform: rotate(22deg);
		background: linear-gradient(110deg, #343a34, #161a17 65%);
		outline: 1px solid #666d64;
	}
	[data-deck='listening-room'] .power.playing {
		background: var(--dn-action, var(--light));
		box-shadow: 0 0 6px var(--dn-action, var(--light));
	}
	[data-deck='halo'] {
		border-radius: 4%;
		background:
			linear-gradient(145deg, #ffffff20, transparent 28%) padding-box,
			linear-gradient(155deg, var(--body-top), var(--well) 88%) padding-box;
		box-shadow: inset 0 0 0 1px var(--deck-trim), inset 0 -4px 7px #0008, 0 4px 10px #0006;
	}
	[data-deck='halo']::before {
		inset: 0;
		border-radius: inherit;
		background: radial-gradient(circle closest-side,
			transparent 81%, var(--record-tint, var(--light)) 89%, transparent);
	}
	[data-deck='halo'] .platter {
		background: radial-gradient(closest-side, #090d12 87%, #2b3842 91%, #0a0d13 96%, #8c9ba8 99%);
		box-shadow: 0 2px 6px #000e, 0 0 12px color-mix(in srgb, var(--record-tint, var(--light)) 60%, transparent);
	}
	[data-deck='halo'] .vinyl::after {
		background:
			conic-gradient(from 24deg, transparent, #a2bad744 12%, transparent 23% 67%, #e4d8cc29 80%, transparent 86%),
			repeating-radial-gradient(circle closest-side, transparent 0 1%, #687f8d31 1.2% 1.6%, #0005 1.9% 2.4%);
	}
	[data-deck='halo'] .power.playing {
		background: var(--record-tint, var(--light));
		box-shadow: 0 0 7px var(--record-tint, var(--light));
	}
	[data-deck='halo'].cropped {
		background: none;
		box-shadow: none;
	}
	[data-deck='halo'].cropped::before {
		inset: -12%;
		background: radial-gradient(circle closest-side, #050a13 65%, var(--record-tint, var(--light)) 73%, transparent 92%);
		opacity: 0.68;
	}
	[data-deck='halo'].cropped.playing::before { opacity: 1; }
	[data-deck='halo'].cropped .platter {
		background: radial-gradient(closest-side, #101114 83%, #181a1c 91%, #080a0c 95%, #17191a 99%);
		box-shadow:
			0 8px 18px #000d,
			0 0 18px 3px var(--record-tint, var(--light)),
			inset 0 0 0 1px #ffffff19;
	}
	[data-deck='halo'].cropped .vinyl {
		border-color: #050607;
		background: radial-gradient(circle, #171719 0 48%, #242425 62%, #111214 88%, #1a1b1b);
		box-shadow: inset 0 0 0 1px #393a3a, inset 0 0 18px #000a;
	}
	[data-deck='halo'].cropped .vinyl::after {
		background:
			conic-gradient(from 8deg, transparent, #e4ddd51b 12%, transparent 23% 52%, #d4e0df18 64%, transparent 74%),
			repeating-radial-gradient(circle closest-side, transparent 0 0.8%, #8c92930a 0.9% 1%, #0002 1.1% 1.3%),
			radial-gradient(circle closest-side, transparent 49%, #05060744 50% 51%, transparent 52% 75%, #03040538 76% 77%, transparent 78%);
	}
	[data-deck='halo'].cropped .sheen {
		background: conic-gradient(from 15deg, transparent 0 4%, #f6f1e629 10%, transparent 21% 46%, #cadce21c 60%, transparent 73%);
	}
	[data-deck='halo'].cropped .pivot {
		background:
			radial-gradient(circle, #171d20 0 35%, #465154 38% 43%, transparent 47%),
			conic-gradient(#e5e5dd, #6b7473 18%, #242b2d 36%, #a1a8a5 56%, #444b4b 73%, #e5e5dd);
		box-shadow: 0 0 0 1px #0a1012, 0 4px 9px #000c, inset 0 1px 2px #fff9;
	}
	[data-deck='halo'].cropped .shaft {
		background: linear-gradient(90deg, #3b4345, #d4d9d6 39%, #838c8a 66%, #293135);
		box-shadow: 2px 3px 4px #000d;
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
