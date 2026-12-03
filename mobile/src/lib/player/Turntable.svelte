<script lang="ts">
	import type { Snippet } from 'svelte';
	import { tr } from '../i18n';
	import { readArtworkPalette } from './artworkPalette';

	let {
		playing,
		position,
		duration,
		stamp,
		onpreview,
		onseek,
		ontoggle,
		children
	}: {
		playing: boolean;
		position: number;
		duration: number;
		stamp: (time: number) => string;
		onpreview: (time: number | null) => void;
		onseek: (time: number) => void;
		ontoggle?: () => void;
		children: Snippet<[(image: HTMLImageElement) => void]>;
	} = $props();
	let tint = $state<string>();
	const progress = $derived(duration > 0 ? Math.max(0, Math.min(1, position / duration)) : 0);
	const armAngle = $derived(16 + progress * 27);
	const faderLabel = $derived(tr('Seek fader', '再生位置フェーダー'));
</script>

<div class="turntable" class:playing style:--record-tint={tint}>
	<div class="stage" style:--arm-angle={armAngle + 'deg'}>
		<div class="platter">
			<div class="vinyl" class:playing data-part="turntable-vinyl">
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
			<span class="counterweight"></span>
			<span class="shaft"></span>
			<span class="cartridge"></span>
		</button>
		<span class="power" class:playing aria-hidden="true"></span>
	</div>
	<div class="fader" style:--played={progress * 100 + '%'}>
		<div class="fader-label">
			<span>{tr('Position', '再生位置')}</span>
			<span>{stamp(position)} / {stamp(duration)}</span>
		</div>
		<input
			type="range"
			min="0"
			max={Math.max(0, duration)}
			step="0.1"
			value={progress * duration}
			aria-label={faderLabel}
			aria-valuetext={stamp(position) + ' / ' + stamp(duration)}
			disabled={duration <= 0 || !ontoggle}
			oninput={(event) => onpreview(event.currentTarget.valueAsNumber)}
			onchange={(event) => onseek(event.currentTarget.valueAsNumber)}
			onpointercancel={() => onpreview(null)}
			onblur={() => onpreview(null)}
		/>
	</div>
</div>

<style>
	.turntable {
		display: grid;
		grid-template-rows: minmax(0, 1fr) auto;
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
		animation: spin 1.8s linear infinite paused;
	}
	.vinyl.playing {
		animation-play-state: running;
	}
	.sleeve {
		position: absolute;
		inset: 2%;
		border-radius: inherit;
		overflow: hidden;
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
			radial-gradient(circle, transparent 0 26%, #15171866 29%, #15171899 95%, #151718 100%),
			repeating-radial-gradient(circle, transparent 0 7%, #080b0966 7.3% 8%, transparent 8.4% 13%);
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
		mask-image: radial-gradient(circle closest-side, transparent 37%, black 38%);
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
	.pivot {
		position: absolute;
		top: 13%;
		left: 90%;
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
		position: absolute;
		top: 13%;
		left: 90%;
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
		transition: transform 220ms ease-out;
	}
	.counterweight {
		position: absolute;
		inset: -10% 27% auto;
		height: 14%;
		border-radius: 25%;
		background:
			repeating-linear-gradient(90deg, #0005 0 1px, transparent 1px 2px),
			linear-gradient(180deg, #606c70, #acb8b8 36%, #40484b 72%, #1c2325);
		box-shadow: 1px 3px 5px #0008;
	}
	.shaft {
		position: absolute;
		inset: 3% 44% 8%;
		border-radius: 0 0 40% 40%;
		background: linear-gradient(90deg, #525f65, #dae2df 44%, #849092 72%, #30393d);
		box-shadow: 1px 2px 4px #000b;
	}
	.cartridge {
		position: absolute;
		inset: auto 31% 1%;
		height: 13%;
		border-radius: 24% 24% 13% 13%;
		transform: rotate(-11deg);
		border: 1px solid #222b2f;
		background: linear-gradient(90deg, #1d2428, #576265 30%, #394349 58%, #222b31);
		box-shadow: 1px 4px 4px #0008;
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
	.fader {
		--fader-rail: linear-gradient(to right, var(--light) var(--played), #171d21 var(--played));
		display: grid;
		margin: 0 5.5% 3.5%;
		padding: 2px 10px;
		border: 1px solid #8c989b60;
		border-radius: 0.45rem;
		background: linear-gradient(#202629, #14191c);
		box-shadow: inset 0 1px 3px #0008, 0 1px 0 #ffffff25;
	}
	.fader-label {
		display: flex;
		justify-content: space-between;
		gap: 0.25rem;
		color: #edf1ee;
		font-size: clamp(0.55rem, 3.3cqh, 0.75rem);
		font-variant-numeric: tabular-nums;
	}
	.fader input {
		appearance: none;
		width: 100%;
		height: clamp(22px, 9cqh, 38px);
		margin: 0;
		border: none;
		background: transparent;
		touch-action: none;
	}
	.fader input::-webkit-slider-runnable-track {
		height: 4px;
		border-radius: 2px;
		background: var(--fader-rail);
		box-shadow: inset 0 1px 2px #0009, 0 0 0 1px #8e9ca15c;
	}
	.fader input::-webkit-slider-thumb {
		appearance: none;
		width: 18px;
		height: 20px;
		margin-top: -8px;
		border: 1px solid #171e22;
		border-radius: 3px;
		background: linear-gradient(90deg, #637178 42%, #dfe6e1 45% 55%, #637178 58%);
		box-shadow: 0 2px 3px #0009, inset 0 1px 0 #ffffff65;
	}
	@container (max-height: 165px) {
		.fader-label {
			display: none;
		}
	}
	@keyframes spin {
		to {
			transform: rotate(1turn);
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.vinyl {
			animation: none;
		}
		.arm,
		.turntable::before {
			transition: none;
		}
	}
</style>
