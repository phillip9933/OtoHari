<script lang="ts">
	import type { Snippet } from 'svelte';
	import type { PlayerLook } from './playerLook';

	let {
		style,
		playing,
		album,
		artist,
		cover
	}: {
		style: Exclude<PlayerLook['style'], 'classic'>;
		playing: boolean;
		album: string;
		artist: string;
		cover: Snippet;
	} = $props();
</script>

<div class="retro-art" data-retro-art={style} class:playing>
	<div class="stage">
		{#if style === 'turntable'}
			<div class="plinth">
				<div class="record">
					<div class="record-label">{@render cover()}</div>
				</div>
				<div class="arm" aria-hidden="true"><span></span></div>
			</div>
		{:else if style === 'cassette'}
			<div class="deck">
				<div class="tape">
					<div class="tape-label">
						<div class="jacket">{@render cover()}</div>
						<div class="liner"><strong>{album}</strong><span>{artist}</span></div>
					</div>
					<div class="tape-window" aria-hidden="true">
						<span class="reel"></span><span class="reel"></span>
					</div>
					<div class="tape-base" aria-hidden="true"></div>
				</div>
				<span class="power" aria-hidden="true"></span>
			</div>
		{:else}
			<div class="receiver">
				<div class="vent" aria-hidden="true"></div>
				<div class="faceplate">
					<div class="jacket">{@render cover()}</div>
					<div class="speaker" aria-hidden="true"></div>
				</div>
				<div class="receiver-display">
					<span class="power" aria-hidden="true"></span><span>{album}</span>
				</div>
			</div>
		{/if}
	</div>
</div>

<style>
	.retro-art {
		width: 100%;
		aspect-ratio: 1;
		display: grid;
		place-items: center;
		container-type: size;
	}
	.stage {
		width: min(96cqw, 96cqh);
		aspect-ratio: 1;
		display: grid;
		place-items: center;
	}
	.plinth,
	.deck,
	.receiver {
		position: relative;
		width: 100%;
		overflow: hidden;
		border-radius: 4%;
		box-shadow:
			inset 0 1px 1px #ffffff38,
			0 8px 16px #0005;
	}
	.plinth {
		display: grid;
		place-items: center;
		aspect-ratio: 1;
		background:
			repeating-linear-gradient(5deg, #855b3d12 0 3px, transparent 3px 9px),
			linear-gradient(155deg, #75543d, #36261d 58%, #1c1513);
	}
	.record {
		position: relative;
		display: grid;
		place-items: center;
		width: 85%;
		aspect-ratio: 1;
		margin-inline-end: 4%;
		border-radius: 50%;
		background:
			conic-gradient(
				from 22deg,
				transparent,
				#afb7d642 10%,
				transparent 18%,
				transparent 49%,
				#b8cbe045 59%,
				transparent 66%
			),
			repeating-radial-gradient(circle, #191a1f 0 1px, #24252b 1.5px 2.5px, #111216 3px 4px);
		box-shadow:
			0 5px 14px #000a,
			inset 0 0 0 2px #0e0e10;
	}
	.record-label {
		position: relative;
		width: 38%;
		aspect-ratio: 1;
		border-radius: 50%;
		overflow: hidden;
		box-shadow: 0 0 0 2px #050505;
	}
	.record-label::after {
		content: '';
		position: absolute;
		inset: 47%;
		border-radius: 50%;
		background: #d4d1c8;
		box-shadow: 0 0 2px #000b;
		pointer-events: none;
	}
	.arm {
		position: absolute;
		top: 9%;
		right: 8%;
		width: 8%;
		aspect-ratio: 1;
		border-radius: 50%;
		background: radial-gradient(circle, #15191a 15%, #a69f91 35%, #454344 43%, #191a1e 68%);
		z-index: 1;
	}
	.arm span {
		position: absolute;
		top: 45%;
		left: 43%;
		width: 14%;
		height: 650%;
		transform: rotate(8deg);
		transform-origin: top center;
		transition: transform 0.65s;
		border-radius: 2px;
		background: linear-gradient(90deg, #4e4b48, #d0c6b0 38%, #777971 78%);
		box-shadow: 3px 3px 6px #000a;
	}
	.arm span::after {
		content: '';
		position: absolute;
		inset: auto -65% -6% -65%;
		height: 14%;
		border-radius: 2px;
		background: #a69479;
	}
	.playing .arm span {
		transform: rotate(24deg);
	}
	.deck {
		display: grid;
		place-items: center;
		aspect-ratio: 1.16;
		background: linear-gradient(165deg, #4b4c47, #222520 56%, #151813);
	}
	.tape {
		width: 88%;
		aspect-ratio: 1.56;
		border: 1px solid #a49d855c;
		border-radius: 6%;
		overflow: hidden;
		display: grid;
		grid-template-rows: 46% 31% 23%;
		background: #282b27;
		box-shadow:
			0 4px 12px #0009,
			inset 0 1px 1px #ece2c568;
	}
	.tape-label {
		display: grid;
		grid-template-columns: min(16cqw, 25%) minmax(0, 1fr);
		align-items: center;
		gap: 3cqw;
		padding: 3% 5%;
		background: linear-gradient(180deg, #f1dda6 63%, #ca754d 63% 73%, #8b4e36 73% 78%, #d9bb82 78%);
		color: #2a1b16;
	}
	.jacket {
		aspect-ratio: 1;
		overflow: hidden;
		border-radius: 6%;
		min-width: 0;
		width: 100%;
	}
	.liner {
		display: grid;
		align-self: start;
		padding-block-start: 1%;
		gap: 0.15em;
		line-height: 1.08;
		font-size: clamp(0.56rem, 4cqw, 1.1rem);
	}
	.liner strong,
	.liner span,
	.receiver-display > span:last-child {
		white-space: nowrap;
		text-overflow: ellipsis;
		overflow: hidden;
	}
	.liner span {
		font-size: 0.78em;
	}
	.tape-window {
		display: flex;
		margin: 1% 15%;
		justify-content: space-around;
		align-items: center;
		border-radius: 70px;
		background: linear-gradient(170deg, #2e3334, #101110);
		box-shadow: inset 0 1px 5px #000;
	}
	.reel {
		width: 20%;
		aspect-ratio: 1;
		border-radius: 50%;
		background:
			radial-gradient(
				circle,
				#252720 27%,
				transparent 29%,
				transparent 50%,
				#414338 51%,
				#20221d 63%
			),
			repeating-conic-gradient(#c4b58e 0deg 20deg, #3d3b34 20deg 60deg);
		box-shadow:
			0 0 0 2px #111,
			0 0 0 6px #5c4739;
	}
	.tape-base {
		margin: 2% 20% 0;
		background:
			radial-gradient(circle at 18% 45%, #0f110e 5%, transparent 6%),
			radial-gradient(circle at 82% 45%, #0f110e 5%, transparent 6%), #363832;
		clip-path: polygon(10% 0, 90% 0, 100% 100%, 0 100%);
	}
	.power {
		flex: none;
		width: clamp(4px, 2cqw, 9px);
		aspect-ratio: 1;
		background: #715936;
		border-radius: 50%;
	}
	.deck > .power {
		position: absolute;
		bottom: 7%;
		right: 7%;
	}
	.playing .power {
		background: #ffd482;
		box-shadow: 0 0 9px #ffbd5b;
	}
	.receiver {
		aspect-ratio: 1.16;
		padding: 5%;
		display: grid;
		grid-template-rows: 8% 1fr auto;
		gap: 6%;
		background:
			repeating-linear-gradient(0deg, #fff1 0 1px, transparent 1px 3px),
			linear-gradient(145deg, #cfcbc0, #827c71 48%, #a09b8f 80%, #5d574e);
	}
	.vent {
		background: repeating-linear-gradient(90deg, #3e3a35 0 2.5%, transparent 2.5% 4%);
		border-radius: 4px;
		opacity: 0.8;
	}
	.faceplate {
		background: #222623;
		display: grid;
		grid-template-columns: 1fr 0.52fr;
		align-items: stretch;
		gap: 5%;
		padding: 4%;
		min-height: 0;
		border-radius: 4px;
		box-shadow: inset 0 2px 8px #0009;
	}
	.receiver .jacket {
		width: 100%;
		height: 100%;
		aspect-ratio: auto;
		border-radius: 3px;
	}
	.speaker {
		border-radius: 3px;
		background:
			radial-gradient(circle, #62665d 20%, transparent 27%) 0 0 / 5px 5px,
			#171a18;
		box-shadow: inset 0 0 5px #000;
	}
	.receiver-display {
		display: flex;
		align-items: center;
		gap: 5%;
		padding: 2% 4%;
		border-radius: 3px;
		background: #222c27;
		color: #ffe39c;
		font: 500 clamp(0.56rem, 4cqw, 1.05rem) monospace;
	}
	.record-label :global(.cover),
	.jacket :global(.cover),
	.record-label :global(img),
	.jacket :global(img) {
		width: 100%;
		height: 100%;
		border-radius: 0;
		aspect-ratio: auto;
		object-fit: cover;
	}
	.record,
	.reel {
		animation: spin 8s linear infinite paused;
	}
	.reel {
		animation-duration: 3s;
	}
	.reel + .reel {
		animation-duration: 4s;
	}
	.playing :is(.record, .reel) {
		animation-play-state: running;
	}
	@keyframes spin {
		to {
			rotate: 1turn;
		}
	}
	@media (prefers-reduced-motion: reduce) {
		.record,
		.reel {
			animation: none;
		}
		.arm span {
			transition: none;
		}
	}
</style>
