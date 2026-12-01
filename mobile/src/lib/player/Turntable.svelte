<script lang="ts">
	import type { Snippet } from 'svelte';

	let { playing, progress, children }: { playing: boolean; progress: number; children: Snippet } =
		$props();
	const armAngle = $derived(16 + Math.max(0, Math.min(1, progress)) * 27);
</script>

<div class="turntable" class:playing style:--arm-angle={armAngle + 'deg'}>
	<div class="platter">
		<div class="vinyl" class:playing data-part="turntable-vinyl">
			<div class="label">{@render children()}</div>
		</div>
		<span class="sheen" aria-hidden="true"></span>
		<span class="spindle" aria-hidden="true"></span>
	</div>
	<span class="pivot" aria-hidden="true"></span>
	<div class="arm" data-part="turntable-arm" aria-hidden="true">
		<span class="counterweight"></span>
		<span class="shaft"></span>
		<span class="cartridge"></span>
	</div>
	<span class="power" class:playing aria-hidden="true"></span>
</div>

<style>
	.turntable {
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
	.turntable::before {
		content: '';
		position: absolute;
		z-index: -1;
		inset: -4% 0 -4% -5%;
		background: radial-gradient(
			circle at 46% 54%,
			color-mix(in oklab, var(--light) 36%, transparent),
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
		width: 88%;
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
		display: grid;
		place-items: center;
		width: 87%;
		aspect-ratio: 1;
		border: 1px solid #17191a;
		border-radius: 50%;
		background:
			repeating-radial-gradient(circle, transparent 0 8%, #080b09a6 8.3% 9%, transparent 9.4% 13%),
			repeating-radial-gradient(circle, #ffffff0a 0 0.55px, transparent 0.8px 1.8px),
			radial-gradient(circle, #171a18, #2a2d2b 62%, #181a19 96%, #292c2a);
		box-shadow: inset 0 0 0 2px #2e3032;
		animation: spin 1.8s linear infinite paused;
	}
	.vinyl.playing {
		animation-play-state: running;
	}
	.label {
		width: 37%;
		aspect-ratio: 1;
		overflow: hidden;
		border-radius: 50%;
		border: 1px solid #0f1214;
		box-shadow: 0 0 0 2px #88908b42;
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
		width: 6%;
		height: 57%;
		transform: translateX(-50%) rotate(var(--arm-angle));
		transform-origin: center top;
		transition: transform 220ms ease-out;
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
