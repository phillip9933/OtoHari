<script lang="ts">
	import type { Snippet } from 'svelte';

	let { playing, progress, children }: { playing: boolean; progress: number; children: Snippet } =
		$props();
	const armAngle = $derived(16 + Math.max(0, Math.min(1, progress)) * 27);
</script>

<div class="turntable" style:--arm-angle={armAngle + 'deg'}>
	<div class="platter">
		<div class="vinyl" class:playing data-part="turntable-vinyl">
			<div class="label">{@render children()}</div>
		</div>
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
		border-radius: 0.88rem;
		border: 1px solid var(--edge-line);
		background:
			repeating-linear-gradient(0deg, #ffffff08 0 1px, transparent 1px 3px),
			linear-gradient(145deg, var(--key-top), var(--body-bottom) 75%);
		box-shadow:
			inset 0 1px 2px #fff5,
			inset 0 -4px 0 #151a1d55,
			0 8px 16px #0005;
	}
	.platter {
		position: absolute;
		display: grid;
		place-items: center;
		top: 50%;
		left: 42%;
		width: 77%;
		aspect-ratio: 1;
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background:
			radial-gradient(circle, #181a1c 66%, transparent 68%),
			repeating-conic-gradient(#9d9e98 0 0.5deg, #4a504c 0.8deg 2deg);
		box-shadow:
			0 0 0 1px #121618,
			0 3px 3px 1px #0008,
			0 6px 11px #0006;
	}
	.vinyl {
		display: grid;
		place-items: center;
		width: 96%;
		aspect-ratio: 1;
		border: 1px solid #17191a;
		border-radius: 50%;
		background:
			conic-gradient(
				from 30deg,
				transparent,
				#abbcc82d 13%,
				transparent 25%,
				transparent 50%,
				#9cafbe35 63%,
				transparent 77%
			),
			repeating-radial-gradient(circle, #25282c 0 0.6px, #181a1c 1px 2px);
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
	.spindle {
		position: absolute;
		width: 4%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: conic-gradient(#bfc9c9, #667171, #e0e9e6, #798681, #bfc9c9);
		box-shadow:
			0 1px 2px #0009,
			inset 0 0 0 1px #444f50;
	}
	.pivot {
		position: absolute;
		top: 17.5%;
		left: 88%;
		width: 11%;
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
		top: 17.5%;
		left: 88%;
		width: 6%;
		height: 58%;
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
		left: 5.5%;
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
		.arm {
			transition: none;
		}
	}
</style>
