<script lang="ts">
	import type { Snippet } from 'svelte';
	import type { MediaLabel } from './layout';

	let {
		label,
		design = 'original',
		orientation = 'horizontal',
		externalControls = false,
		title,
		artist,
		playing,
		progress,
		children,
		dial
	}: {
		label: MediaLabel;
		design?: 'original' | 'portable' | 'deck';
		orientation?: 'horizontal' | 'vertical';
		externalControls?: boolean;
		title: string;
		artist: string;
		playing: boolean;
		progress: number;
		children: Snippet;
		dial: Snippet;
	} = $props();
</script>

<div
	class="chassis"
	data-cassette-design={design}
	class:playing
	class:externalControls
	class:vertical={orientation === 'vertical'}
>
	<div class="cassette" data-part="cassette" data-label={label} aria-hidden="true">
		<span class="fastener start"></span><span class="fastener end"></span>
		<div class="label">
			{#if label === 'artwork'}<div class="thumb">{@render children()}</div>{/if}
			<div class="title"><strong>{title}</strong><small>{artist}</small></div>
		</div>
		<div class="window">
			{#each [1 - progress, progress] as tape, i (i)}
				<div class="reel" style:--pack={34 + tape * 15 + '%'}>
					<span data-part="cassette-reel"></span>
				</div>
			{/each}
		</div>
		{#if orientation === 'vertical'}
			<div class="tape-spec"><b>A</b><i></i><span>STEREO</span><strong>90</strong></div>
		{/if}
		<div class="head" aria-hidden="true"><i></i><i></i><i></i></div>
	</div>
	{#if !externalControls}
		<div class="panel">
			<span class="indicator" aria-hidden="true"></span>
			<span class="vents" aria-hidden="true"></span>
			{@render dial()}
		</div>
	{/if}
</div>

<style>
	.chassis {
		display: grid;
		grid-template-columns: minmax(0, 1fr) minmax(2rem, 17%);
		gap: 3%;
		align-items: stretch;
		width: min(95%, 26rem);
		width: min(96cqw, 148cqh);
		padding: 4%;
		padding: min(3.6cqw, 5.6cqh);
		border: 1px solid var(--deck-trim);
		border-radius: 0.85rem;
		background:
			linear-gradient(155deg, #ffffff22, transparent 45%, #0005),
			var(--deck-texture, linear-gradient(140deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			inset 0 1px 2px #fffa,
			inset 0 -4px 7px #0006,
			0 4px 12px #0006;
	}
	.chassis.externalControls {
		grid-template-columns: minmax(0, 1fr);
	}
	.chassis.vertical {
		position: relative;
		width: min(95%, 17rem);
		width: min(98cqw, 66cqh);
		height: min(95%, 25rem);
		height: min(96cqh, 157cqw);
		padding: 0;
		border-radius: 1rem 0.5rem 0.5rem 1rem;
		background: linear-gradient(150deg, #34404a 0%, #161b21 30%, #10171e);
		box-shadow:
			inset 0 0 0 5px #89a3b92a,
			inset 0 0 22px #000d,
			0 4px 12px #0009;
	}
	.vertical .cassette {
		position: absolute;
		top: 50%;
		left: 50%;
		min-height: 0;
		width: min(89cqh, 142cqw);
		transform: translate(-50%, -50%) rotate(-90deg);
		border-radius: 0.5rem;
		box-shadow:
			0 0 0 1px #758b97,
			inset 0 0 0 4px #b8c8d137,
			inset 0 -5px 10px #0009;
	}
	.vertical .label {
		border-inline-start-width: 7px;
		border-image: linear-gradient(#72a7aa 0 50%, #d4a57a 50%) 1;
	}
	.vertical .title > * {
		font-size: clamp(0.6rem, 4.5cqw, 1.05rem);
	}
	.vertical .title small {
		font-size: 0.76em;
	}
	.vertical .panel {
		position: absolute;
		inset: auto 0.35rem 0.35rem auto;
		padding: 0.25rem;
		display: block;
	}
	.vertical .indicator,
	.vertical .vents {
		display: none;
	}
	.cassette {
		position: relative;
		display: grid;
		grid-template-rows: 1fr 1.5fr 0.45fr;
		gap: 6%;
		aspect-ratio: 1.56;
		min-width: 0;
		padding: 7% 10% 0;
		border-radius: 0.55rem;
		background:
			repeating-linear-gradient(0deg, #fff0 0 2px, #fff1 2.5px, #fff0 3px),
			linear-gradient(160deg, #303d40, #151f24 50%, #253136);
		box-shadow:
			0 0 0 2px #111a1d,
			inset 0 0 0 2px #99adad45,
			inset 0 -5px 10px #0009;
		color: #f6f5eb;
	}
	.fastener {
		position: absolute;
		top: 6%;
		width: 3%;
		aspect-ratio: 1;
		border: 1px solid #151a1d;
		border-radius: 50%;
		background: linear-gradient(145deg, #b8c2c4 41%, #222d32 46% 57%, #859598 62%);
	}
	.start {
		left: 3%;
	}
	.end {
		right: 3%;
	}
	.label {
		display: flex;
		align-items: center;
		min-width: 0;
		min-height: 0;
		gap: 5%;
		padding: 0 4%;
		border-radius: 0.25rem 0.25rem 0.1rem 0.1rem;
		border-inline-start: 3px solid var(--light);
		background: #e9e2ce;
		color: #252b2c;
	}
	.thumb {
		flex: 0 0 min(22%, 1.9rem);
		overflow: hidden;
		border-radius: 2px;
	}
	.thumb :global(.cover) {
		border-radius: inherit;
	}
	.title {
		min-width: 0;
	}
	.title > * {
		display: block;
		overflow: hidden;
		white-space: nowrap;
		text-overflow: ellipsis;
		font-size: 0.7rem;
		font-size: clamp(0.46rem, 3.5cqw, 0.82rem);
		line-height: 1.15;
	}
	.title small {
		opacity: 0.75;
		font-size: 0.7em;
	}
	.window {
		position: relative;
		display: grid;
		grid-template-columns: repeat(2, 37%);
		justify-content: space-between;
		align-items: center;
		padding: 0 4%;
		min-height: 0;
		overflow: hidden;
		border: 1px solid #82979d7d;
		border-radius: 999px;
		background: linear-gradient(#101719, #2c3537 50%, #0e1518);
		box-shadow: inset 0 0 6px #000d;
	}
	.window::before,
	.window::after {
		content: '';
		position: absolute;
		pointer-events: none;
	}
	.window::before {
		inset: 22% 20%;
		background: linear-gradient(#8f6446, #3b1c13 12% 87%, #795840);
		opacity: 0.68;
	}
	.window::after {
		inset: 0;
		background: linear-gradient(142deg, #fff2 5%, #fff1 41%, transparent 42%);
	}
	.reel {
		position: relative;
		display: grid;
		place-items: center;
		aspect-ratio: 1;
		border-radius: 50%;
		background: radial-gradient(circle, #3e2923 var(--pack), transparent var(--pack)), #15191b;
	}
	.reel span {
		width: 64%;
		aspect-ratio: 1;
		border-radius: 50%;
		background:
			radial-gradient(circle, #152125 21%, #4d5958 23% 30%, transparent 33%),
			repeating-conic-gradient(from 15deg, #c9c7b5 0 25deg, #3f5459 28deg 56deg, #c9c7b5 59deg);
		box-shadow:
			0 0 0 1px #bcc6bd,
			0 2px 4px #000b;
		animation: spool-turn 3.7s linear infinite paused;
	}
	.reel:last-child span {
		animation-duration: 2.9s;
	}
	.playing .reel span {
		animation-play-state: running;
	}
	.head {
		display: flex;
		justify-content: space-evenly;
		align-items: center;
		width: 70%;
		margin-inline: auto;
		background: #121b20;
		border: 1px solid #77898b52;
		border-bottom: 0;
		border-radius: 0.33rem 0.33rem 0 0;
	}
	.head i {
		width: 7%;
		aspect-ratio: 1;
		background: #040708;
		border: 1px solid #7a868869;
		border-radius: 50%;
	}
	.head i:nth-child(2) {
		width: 16%;
		aspect-ratio: 2;
		border-radius: 2px;
	}
	.panel {
		display: grid;
		grid-template-rows: auto 1fr auto;
		place-items: center;
		gap: 10%;
		min-width: 0;
		padding: 18% 3%;
		border-radius: 0.35rem;
		background: #12191d;
		box-shadow:
			inset 0 0 0 1px #a0a9a480,
			inset 0 0 8px #000a;
		--rotary-size: min(44px, 12cqw, 21cqh);
		--accent: var(--light);
		--dn-focus: var(--light);
	}
	.indicator {
		width: 27%;
		max-width: 0.65rem;
		height: 3px;
		border-radius: 6px;
		background: #788184;
	}
	.playing .indicator {
		background: var(--light);
		box-shadow: 0 0 5px var(--light);
	}
	.vents {
		width: 56%;
		height: 100%;
		background: radial-gradient(circle, #66747b 0 25%, transparent 31%) 50% 50% / 5px 5px;
	}
	/* The upright preset turns the tape as a complete object inside the bay. */
	.vertical .cassette {
		padding: 0;
		gap: 0;
		background:
			linear-gradient(180deg, #ffffff1a, transparent 8%, transparent 88%, #0008),
			linear-gradient(110deg, #222b2d, #171d1f 53%, #263033);
		box-shadow:
			0 0 0 2px #080d0e,
			inset 0 0 0 3px #85919255,
			inset 0 0 20px #000b,
			0 6px 12px #000a;
	}
	.vertical .cassette::before {
		content: '';
		position: absolute;
		inset: 9% 4% 6%;
		border: 1px solid #79898972;
		border-radius: 0.3rem;
		background: linear-gradient(155deg, #d9e5da12, transparent 42%, #0004);
	}
	.vertical .label {
		position: absolute;
		inset: 12% 10% 14%;
		display: block;
		padding: 4% 5%;
		border: 1px solid #a6a393;
		border-radius: 0.2rem;
		background: linear-gradient(
			180deg,
			#e6dbb6 0 5%,
			#bb8952 5% 7%,
			#eee3c8 7% 9%,
			#7d9c93 9% 11%,
			#eee3c8 11% 13%,
			#c2a66c 13% 15%,
			#e9e1cc 15% 100%
		);
		box-shadow:
			0 2px 6px #000a,
			inset 0 0 0 1px #fff7;
		color: #252b2c;
	}
	.vertical .label::after {
		content: '';
		position: absolute;
		inset: 35% 5% auto;
		height: 1px;
		background: #7874679e;
	}
	.vertical .title {
		position: absolute;
		inset: 15.5% 6% auto;
		max-width: 88%;
	}
	.vertical .title > * {
		font-size: clamp(0.65rem, 4cqw, 1rem);
		font-style: italic;
	}
	.vertical .title small {
		font-size: 0.68em;
		font-style: normal;
		letter-spacing: 0.04em;
	}
	.vertical .thumb {
		position: absolute;
		inset: 18% 6% auto auto;
		width: 14%;
		max-width: 2.25rem;
	}
	.vertical:has(.thumb) .title {
		max-width: 68%;
	}
	.vertical .window {
		position: absolute;
		inset: 43% 14% 17%;
		grid-template-columns: repeat(2, 31%);
		padding: 0 4%;
		border: 2px solid #151b1c;
		border-radius: 999px;
		background: linear-gradient(#171d1e, #3e4846 48%, #121717);
		box-shadow:
			inset 0 0 0 1px #b6bab278,
			0 1px 1px #fff9;
	}
	.vertical .window::before {
		inset: 28% 20%;
		background: linear-gradient(#76503d, #2a1814 20% 80%, #705141);
	}
	.vertical .reel {
		background: radial-gradient(circle, #4d3327 var(--pack), transparent var(--pack)), #0c1414;
		box-shadow: 0 0 0 1px #afc1b577;
	}
	.vertical .reel span {
		width: 65%;
		background:
			radial-gradient(circle, #39423d 0 23%, #d8d8c7 25% 33%, transparent 35%),
			repeating-conic-gradient(
				from 15deg,
				#e4e3d3 0 20deg,
				#687872 22deg 32deg,
				#d3d5c6 35deg 60deg
			);
		box-shadow:
			0 0 0 2px #c7cbbd,
			inset 0 0 3px #131c19,
			0 1px 4px #000a;
	}
	.vertical .head {
		position: absolute;
		inset: auto 29% 1%;
		width: auto;
		height: 8%;
		background: #141b1b;
		border-color: #97a5a063;
	}
	.vertical .fastener {
		z-index: 1;
	}

	/* A portable metal-shell player with a narrow window and recessed tape. */
	.chassis[data-cassette-design='portable'] {
		border-radius: 0.32rem;
		background:
			linear-gradient(90deg, transparent 82%, #e5edf0 82% 91%, #758995 92%),
			linear-gradient(150deg, #ffffff30, transparent 20% 75%, #0004),
			linear-gradient(145deg, var(--body-top), var(--body-bottom));
		box-shadow:
			inset 0 0 0 2px #dce5eab0,
			0 5px 12px #000a;
	}
	.chassis[data-cassette-design='portable'] .cassette {
		border-radius: 0.18rem;
		background: linear-gradient(145deg, #202e33, #0e1a20);
		box-shadow:
			inset 0 0 0 2px #d3e1e46b,
			0 2px 8px #0008;
	}
	.chassis[data-cassette-design='portable'] .label {
		border: 0;
		background: linear-gradient(160deg, #d9e5e4, #aabec1);
		color: #1c3339;
	}
	.chassis[data-cassette-design='portable'] .window {
		border-radius: 0.15rem;
		border-width: 3px;
		background: linear-gradient(#0c161b, #30454a, #111d24);
	}
	.chassis[data-cassette-design='portable'] .reel span {
		background:
			radial-gradient(circle, #d3e5e5 0 15%, #293b42 18% 32%, transparent 35%),
			repeating-conic-gradient(#c4d4d4 0 22deg, #354c54 25deg 36deg, #859fa1 40deg 60deg);
	}
	.chassis.vertical[data-cassette-design='portable']::before {
		content: '';
		position: absolute;
		z-index: 2;
		inset: 2% auto 2% 3%;
		width: 3%;
		border-radius: 4px;
		background: linear-gradient(90deg, #f2f3eb, #99afb9 55%, #647984);
		box-shadow: 1px 0 3px #0009;
		pointer-events: none;
	}
	/* A brushed deck with a broad, smoked tape window and restrained markings. */
	.chassis[data-cassette-design='deck'] {
		border-radius: 0.28rem;
		background:
			repeating-linear-gradient(90deg, #fff1 0 1px, transparent 1px 3px),
			linear-gradient(140deg, #dedfd7, #8c9796 48%, #d6dbd4);
		border-color: #d3ddd8;
		box-shadow:
			inset 0 0 0 2px #f4f5e9a0,
			0 5px 12px #000a;
	}
	.chassis[data-cassette-design='deck'] .cassette {
		border-radius: 0.16rem;
		background: linear-gradient(#293338, #0a1115 58%, #303c40);
		box-shadow:
			0 0 0 3px #202b30,
			inset 0 0 0 2px #9ea9a589,
			inset 0 -5px 9px #0009;
	}
	.chassis[data-cassette-design='deck'] .label {
		border: 0;
		border-bottom: 1px solid #85908a;
		background: linear-gradient(#f1f0e8, #cfd4cf);
		color: #202726;
	}
	.chassis[data-cassette-design='deck'] .window {
		border-radius: 0.18rem;
		border-color: #687a78;
		background: linear-gradient(#11191d, #46524f 47%, #0b1114);
	}
	.chassis[data-cassette-design='deck'] .reel span {
		background:
			radial-gradient(circle, #c3cfc8 0 18%, #28383a 24% 40%, transparent 43%),
			repeating-conic-gradient(#1f3034 0 36deg, #acb9b1 38deg 48deg, #1f3034 50deg 60deg);
	}
	.chassis.vertical[data-cassette-design='deck'] .label {
		border: 1px solid #a6aaa3;
	}
	.chassis.vertical[data-cassette-design='deck'] .window {
		border-radius: 0.15rem;
	}

	.tape-spec {
		position: absolute;
		top: 5%;
		left: 12%;
		width: 76%;
		height: 7%;
		display: flex;
		align-items: center;
		gap: 0.6em;
		font: 700 clamp(0.45rem, 3cqw, 0.74rem)/1 ui-monospace, monospace;
		letter-spacing: 0.15em;
		color: #eee9dc;
	}
	.tape-spec b {
		background: #eee9dc;
		color: #161b1c;
		padding: 0.14em 0.28em;
		border-radius: 2px;
	}
	.tape-spec i {
		flex: 1;
		height: 40%;
		background: repeating-linear-gradient(110deg, #f4b75d 0 3px, transparent 3px 5px);
	}
	.tape-spec strong { font: italic 900 1.6em/1 system-ui, sans-serif; }
	.vertical .title strong { font-size: clamp(0.72rem, 5.3cqw, 1.25rem); }
	.vertical .title small { font-size: clamp(0.56rem, 4.1cqw, 1rem); }
	.vertical .cassette::after {
		content: '';
		position: absolute;
		inset: 0;
		border-radius: inherit;
		pointer-events: none;
		background: linear-gradient(53deg, transparent 36%, #dceaf411 36.3%, #f0ffff04 57%, transparent 57.2%);
	}
	.vertical .window::after {
		content: '';
		position: absolute;
		width: 24%;
		height: 42%;
		left: 38%;
		top: 29%;
		border-radius: 2px;
		background:
			repeating-linear-gradient(90deg, #d2cab8a6 0 1px, transparent 1px 10%) center / 90% 15% no-repeat,
			linear-gradient(145deg, #ffffff34, transparent 44%, #06090999);
		box-shadow: inset 0 2px 4px #000b, 0 1px 1px #fff4;
	}
	.chassis.vertical[data-cassette-design='original'] .label {
		background: linear-gradient(#eddfb9 0 4%, #d64e29 4% 7%, #ed983e 7% 10%, #edbd4d 10% 13%, #f1e8cd 13% 100%);
	}
	.chassis.vertical[data-cassette-design='portable'] .label {
		background: linear-gradient(180deg, #177a8e 0 5%, #e2e5db 5% 7%, #153856 7% 12%, #cddbd9 12%, #a5b7bc);
	}
	.chassis.vertical[data-cassette-design='portable'] .window {
		inset: 40% 10% 15%;
		border-radius: 5px;
		padding: 0 6%;
		grid-template-columns: repeat(2, 29%);
		background: linear-gradient(165deg, #19282e, #243842 49%, #091418 50%, #203742);
	}
	.chassis.vertical[data-cassette-design='deck'] .tape-spec i {
		background: linear-gradient(90deg, #d1432f 65%, #dc8c32 65% 85%, #d8dbcf 85%);
	}
	.chassis.vertical[data-cassette-design='deck'] .window {
		inset: 40% 6% 16%;
		padding: 0 9%;
		grid-template-columns: repeat(2, 28%);
		background:
			linear-gradient(90deg, transparent 12%, #141a1c 12% 88%, transparent 88%),
			repeating-linear-gradient(90deg, #10171a 0 2px, #697375 2px 3px, #282e31 3px 5px);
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
