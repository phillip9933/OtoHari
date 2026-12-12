<script lang="ts">
	import type { Snippet } from 'svelte';
	import type { Section } from '../boards/layout';
	import { tr } from '../i18n';
	import CassetteDeck from './CassetteDeck.svelte';
	import CdDeck from './CdDeck.svelte';
	import RotaryControl from './RotaryControl.svelte';
	import Turntable from './Turntable.svelte';

	let {
		mechanism,
		full = false,
		wide = false,
		finish = 'theme',
		mediaLabel = 'artwork',
		mediaOrientation = 'horizontal',
		cassetteDesign = 'original',
		cdDesign = 'clear',
		deckDesign,
		armDesign,
		recordCoverage,
		spinArtwork,
		recordSpeed,
		haptics = 'soft',
		trackKey,
		title,
		artist,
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
		full?: boolean;
		wide?: boolean;
		finish?: Section['artworkFinish'];
		mediaLabel?: Section['mediaLabel'];
		mediaOrientation?: Section['mediaOrientation'];
		cassetteDesign?: Section['cassetteDesign'];
		cdDesign?: Section['cdDesign'];
		deckDesign?: Section['deckDesign'];
		armDesign?: Section['armDesign'];
		recordCoverage?: Section['recordCoverage'];
		spinArtwork?: boolean;
		recordSpeed?: Section['recordSpeed'];
		haptics?: Section['buttonHaptics'];
		trackKey: string;
		title: string;
		artist: string;
		playing: boolean;
		duration: number;
		position: number;
		stamp: (time: number) => string;
		onseek: (time: number) => void;
		onpreview: (time: number | null) => void;
		ontoggle?: () => void;
		children: Snippet<[onimage?: (image: HTMLImageElement) => void]>;
	} = $props();
	const progress = $derived(duration > 0 ? Math.min(1, Math.max(0, position / duration)) : 0);
</script>

<div
	class="artwork"
	class:full
	class:wide
	data-part="hardware-artwork"
	data-finish={finish}
	data-mechanism={mechanism}
	data-cd-design={mechanism === 'cd' ? cdDesign : undefined}
	data-deck={mechanism === 'turntable' ? deckDesign : undefined}
	data-media-orientation={mechanism === 'cassette' ? mediaOrientation : undefined}
>
	{#if full && !wide && mechanism === 'cd' && cdDesign === 'portable'}
		<div class="portable-housing" data-part="portable-cd-housing" aria-hidden="true"></div>
	{/if}
	{#if full && !wide && mechanism === 'cassette' && mediaOrientation === 'vertical'}
		<div class="tape-badge" data-shell={cassetteDesign} aria-hidden="true">
			<b>オトハリ</b>
			<span>{cassetteDesign === 'deck' ? 'STEREO RECORDER' : cassetteDesign === 'portable' ? 'STEREO' : 'AUTO REVERSE'}</span>
		</div>
	{/if}
	<div class="mechanism-frame">
		{#key trackKey}
			{#if mechanism === 'turntable'}
				<div class="turntable-assembly">
					<Turntable
						{deckDesign}
						cropped={full && !wide && deckDesign === 'halo'}
						{armDesign}
						{recordCoverage}
						{spinArtwork}
						{recordSpeed}
						{playing}
						{position}
						{duration}
						{ontoggle}
						{children}
					/>
				</div>
			{:else if mechanism === 'cd'}
				<CdDeck
					label={mediaLabel}
					design={cdDesign}
					{title}
					{artist}
					{playing}
					{spinArtwork}
					{ontoggle}
					immerse={full && !wide}
				>
					{@render children()}
				</CdDeck>
			{:else}
				<CassetteDeck
					label={mediaLabel}
					design={cassetteDesign}
					orientation={mediaOrientation}
					externalControls={full}
					{title}
					{artist}
					{playing}
					{progress}
				>
					{@render children()}
					{#snippet dial()}
						<RotaryControl
							label={tr('Seek dial', '再生位置ダイヤル')}
							description={stamp(position) + ' / ' + stamp(duration)}
							max={duration}
							step={Math.min(1, duration || 1)}
							value={position}
							disabled={!duration}
							{onpreview}
							oncommit={(seconds) => {
								onpreview(null);
								if (duration > 0) onseek(seconds);
							}}
							oncancel={() => onpreview(null)}
							{haptics}
						/>
					{/snippet}
				</CassetteDeck>
			{/if}
		{/key}
	</div>
</div>

<style>
	.artwork {
		--body-top: #3d474a;
		--body-bottom: #242b30;
		--deck-trim: #6d7b7e;
		--well: #161a1d;
		--jog-light: #aab8be;
		--jog-dark: #303a41;
		--light: #ffad78;
		display: grid;
		place-items: center;
		container-type: size;
		width: 100%;
		height: 100%;
		min-width: 0;
		min-height: 0;
		overflow: hidden;
		border-radius: inherit;
	}
	.artwork[data-finish='theme'] {
		--body-top: var(--surface, #3d474a);
		--deck-trim: var(--line, #6d7b7e);
		--light: var(--dn-action, #ffad78);
	}
	.artwork[data-finish='silver'] {
		--body-top: #d6dedf;
		--body-bottom: #899797;
		--deck-trim: #f4faf8;
		--jog-light: #eef4f1;
		--jog-dark: #667779;
		--light: #aef3c7;
	}
	.artwork[data-finish='ivory'] {
		--body-top: #e4dbbf;
		--body-bottom: #a49a81;
		--deck-trim: #f6edd8;
		--jog-light: #efdfb4;
		--jog-dark: #746750;
		--light: #ffc16b;
	}
	.artwork[data-finish='cobalt'] {
		--body-top: #3d5e89;
		--body-bottom: #1a2e54;
		--deck-trim: #819ac3;
		--jog-light: #aac4e9;
		--jog-dark: #29364f;
		--light: #a8e5fc;
	}
	.artwork[data-finish='berry'] {
		--body-top: #834963;
		--body-bottom: #48243d;
		--deck-trim: #c487a4;
		--jog-light: #efb7d0;
		--jog-dark: #4b2a44;
		--light: #ffc4be;
	}
	.artwork[data-finish='walnut'] {
		--body-top: #795236;
		--body-bottom: #40291f;
		--deck-trim: #aa8058;
		--deck-texture: url('./walnut-veneer.webp');
		--light: #ffbb7b;
	}
	.artwork[data-mechanism='turntable']:not([data-finish='theme']) {
		background: var(--deck-texture, linear-gradient(145deg, var(--body-top), var(--body-bottom)))
			center / cover;
	}
	.artwork[data-finish='theme'] :global(.turntable:not([data-deck='halo'])),
	.artwork[data-finish='walnut'] :global(.turntable:not([data-deck='halo'])),
	:global([data-player-finish='graphite']) .artwork[data-finish='graphite'],
	:global([data-player-finish='silver']) .artwork[data-finish='silver'],
	:global([data-player-finish='walnut']) .artwork[data-finish='walnut'],
	:global([data-player-finish='graphite'])
		.artwork[data-finish='graphite']
		:global(.turntable:not([data-deck='halo'])),
	:global([data-player-finish='silver'])
		.artwork[data-finish='silver']
		:global(.turntable:not([data-deck='halo'])) {
		background: none;
	}
	.mechanism-frame {
		display: grid;
		place-items: center;
		width: 100%;
		height: 100%;
		min-height: 0;
		min-width: 0;
		container-type: size;
	}
	.artwork.full[data-mechanism] {
		position: relative;
		background:
			linear-gradient(180deg, #0a0e1330, transparent 20%, #0d151db3 56%, #0c131a 91%),
			repeating-linear-gradient(0deg, transparent 0 2px, #ffffff12 3px, transparent 4px),
			var(--deck-texture, linear-gradient(140deg, var(--body-top), var(--body-bottom))) center /
				cover;
	}
	.tape-badge {
		position: absolute;
		top: 1%;
		height: 8%;
		width: 60%;
		left: 20%;
		display: flex;
		align-items: center;
		justify-content: center;
		gap: 0.55rem;
		color: #fff4db;
		letter-spacing: 0.08em;
		text-shadow: 0 1px 2px #0008;
	}
	.tape-badge b { font-size: clamp(0.78rem, 4cqw, 1.25rem); }
	.tape-badge span {
		font: 700 clamp(0.46rem, 2.2cqw, 0.72rem)/1.2 system-ui, sans-serif;
		border-left: 1px solid currentColor;
		padding-left: 0.55rem;
	}
	.tape-badge[data-shell='deck'] {
		color: #242c30;
		text-shadow: 0 1px #fff7;
	}
	.tape-badge[data-shell='portable'] span {
		color: #ffcd7b;
		letter-spacing: 0.24em;
	}
	.artwork.full[data-mechanism='cassette'][data-media-orientation='vertical']:not(.wide) {
		background-blend-mode: soft-light, normal, normal, normal;
		background:
			url('./satin-grain.webp') center / 180px,
			linear-gradient(90deg, transparent 72%, #0004 72.3%, #fff2 72.65%, transparent 73%),
			linear-gradient(160deg, #ffffff32, transparent 24%, #0005 90%),
			var(--deck-texture, linear-gradient(145deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			inset 0 0 0 3px #101719,
			inset 0 0 0 5px var(--deck-trim),
			inset 0 -7px 12px #0009;
	}
	.artwork.full[data-mechanism='cd'][data-cd-design='clear']:not(.wide) {
		background:
			linear-gradient(90deg, #0002, transparent 3% 97%, #0002),
			linear-gradient(160deg, #ffffff50, transparent 35%, #0002),
			var(--deck-texture, linear-gradient(155deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			inset 0 0 0 3px #161e22,
			inset 0 0 0 5px var(--deck-trim),
			inset 0 -8px 12px #0005;
	}
	.artwork.full::before {
		content: '';
		position: absolute;
		inset: 54% 2.5% 1.8%;
		border-radius: 0.85rem;
		border: 1px solid #a7bcc430;
		background: linear-gradient(156deg, #ffffff0c, transparent 44%, #0003);
		box-shadow:
			inset 0 1px 0 #fff1,
			0 2px 8px #0005;
		pointer-events: none;
	}
	.artwork.full[data-mechanism='cassette'][data-media-orientation='vertical']:not(.wide)::before {
		inset: 10.5% 2% 26% 74%;
		border-radius: 0.45rem 1rem 1rem 0.45rem;
		background: linear-gradient(90deg, #292227, #161c21 40%, #0c131a);
		border-color: #edc3d15c;
		box-shadow:
			inset 2px 0 2px #ebbac329,
			0 3px 12px #0007;
	}
	.artwork.full[data-mechanism='cassette']::before {
		border-radius: 0.5rem;
	}
	.artwork.full[data-mechanism='cd']::before {
		border-radius: 1.15rem 0.6rem 0.6rem 1.15rem;
	}
	.artwork.full.wide::before {
		inset-inline-end: 43%;
	}
	.artwork.full .mechanism-frame {
		position: absolute;
		inset: 6% 3% auto;
		width: auto;
		height: 49%;
	}
	.artwork.full[data-mechanism='cassette'][data-media-orientation='vertical']:not(.wide)
		.mechanism-frame {
		inset: 10.5% 27% 26% 2%;
		height: auto;
	}
	.artwork.full[data-mechanism='cd'][data-cd-design='clear']:not(.wide) .mechanism-frame {
		inset: 10% 0.5% 43%;
		height: auto;
	}
	.artwork.full[data-mechanism='cd'][data-cd-design='clear']:not(.wide)::before {
		inset: 59% 1.4% 1%;
		background: linear-gradient(155deg, #ffffff35, #ffffff0a 35%, #00000018);
		border-color: #574e3980;
		box-shadow:
			inset 0 1px 2px #fff8,
			inset 0 -2px 4px #0004,
			0 2px 5px #0004;
	}
	.artwork.full[data-cd-design='portable']:not(.wide) {
		background:
			linear-gradient(155deg, #ffffff32, transparent 22%, #0007 98%),
			var(--deck-texture, linear-gradient(155deg, var(--body-top), var(--body-bottom))) center /
				cover;
		box-shadow:
			inset 0 0 0 2px #12191b,
			inset 0 0 0 4px var(--deck-trim),
			inset 0 -9px 14px #0008;
	}
	.artwork.full[data-cd-design='portable']:not(.wide)::before {
		display: none;
	}
	/* The window ends above row 23. Rows 23–28 are reserved for transport
	   controls, even when the player is wider than a typical phone. */
	.portable-housing {
		position: absolute;
		pointer-events: none;
		top: 8.5%;
		left: 2%;
		width: 96%;
		height: 61.5%;
		border: 1px solid #101517;
		border-radius: 13% 13% 20% 20% / 10% 10% 13% 13%;
		background:
			url('./satin-grain.webp') center / 160px,
			radial-gradient(ellipse at 75% -12%, #ffffff32, transparent 46%),
			linear-gradient(155deg, var(--body-top), var(--body-bottom) 70%, #171d20);
		background-blend-mode: soft-light, normal, normal;
		box-shadow:
			inset 0 2px 2px #ffffff6b, inset 2px 0 3px #ffffff29,
			inset 0 -5px 2px #080d11a8, inset 0 -8px 13px #0007,
			0 5px 9px #0009;
	}
	.portable-housing::after {
		content: '';
		position: absolute;
		bottom: 21%;
		left: 39%;
		width: 22%;
		height: 2%;
		background: repeating-linear-gradient(105deg, #080d10 0 2px, #ffffff36 2px 3px, transparent 3px 6px);
		border-radius: 2px;
	}
	.artwork.full[data-cd-design='portable']:not(.wide) .mechanism-frame {
		top: 8.5%;
		left: 2%;
		width: 96%;
		height: 48%;
	}
	.artwork.full[data-deck='halo']:not(.wide) .mechanism-frame {
		inset: 10% 0 29% -28%;
		height: auto;
	}
	.artwork.full[data-deck='halo']:not(.wide)::before {
		inset: 69% 2% 1%;
		border-color: #d2c0a82b;
		background: linear-gradient(158deg, #a598831f, #080b10b8 70%);
	}
	.artwork.full[data-deck='halo']:not(.wide) .turntable-assembly {
		width: min(100cqw, 99cqh);
		justify-self: start;
	}
	.artwork.full.wide[data-mechanism] .mechanism-frame {
		inset-block-start: 7%;
		height: 48%;
	}
	.artwork.full.wide .mechanism-frame {
		inset-inline: 3% auto;
		width: 50%;
	}
	.turntable-assembly {
		width: 95%;
		width: min(96cqw, 96cqh);
	}
</style>
