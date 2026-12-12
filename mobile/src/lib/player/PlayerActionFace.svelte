<script lang="ts">
	import { buttonFeedback } from './buttonStyle';
	import { Play, Pause, CirclePause, SquarePause } from '@lucide/svelte';
	import type { Section } from '../boards/layout';
	import { gridIconSize } from './grid';
	import { explicitPlayerGlyph } from './glyphs';
	import { deckFeedback } from './deckFeedback';
	let {
		section,
		glyph,
		label,
		size = 24,
		defaultLabel = false,
		fill = false,
		playback,
		engaged = false
	}: {
		section?: Section;
		glyph: typeof Play;
		label: string;
		size?: number;
		defaultLabel?: boolean;
		fill?: boolean;
		playback?: 'play' | 'pause';
		engaged?: boolean;
	} = $props();
	const icon = $derived(section?.icon ?? 'default');
	const displayLabel = $derived(section?.showLabel ?? (icon === 'none' || defaultLabel));
	const paired = $derived(icon === 'play' || icon === 'circle-play' || icon === 'square-play');
	const Glyph = $derived(
		icon === 'none'
			? null
			: icon === 'default'
				? glyph
				: playback === 'pause' && paired
					? icon === 'circle-play'
						? CirclePause
						: icon === 'square-play'
							? SquarePause
							: Pause
					: (explicitPlayerGlyph(icon) ?? glyph)
	);
	const style = $derived(section?.buttonStyle ?? 'outline');
	const trim = $derived(
		section?.grid && style !== 'outline' && !section.buttonOrientation ? 6 : 0
	);
	const gridRoom = $derived(
		`max(0px,min(calc((var(--player-tile-width, 100cqw) - 2 * var(--field-padding, 0px)) / var(--grid-group-count, 1)), calc(var(--player-tile-height, 100cqh) - 2 * var(--field-padding, 0px) - ${displayLabel ? '1.6em' : '0px'})) - ${trim}px)`
	);
	const iconPixels = $derived(
		section?.iconSize ?? (section?.grid ? gridIconSize(section.id) : size)
	);
	// Leave room for the housing around the glyph unless the tile is already full.
	const facePixels = $derived(style === 'outline' ? iconPixels : Math.round(iconPixels / 0.6));
	const glyphSize = $derived(
		section?.grid
			? section.iconMode === 'fill'
				? gridRoom
				: `min(${facePixels}px, ${gridRoom})`
			: `max(${facePixels}px, var(--player-face-size, 0px))`
	);
	let face: HTMLSpanElement | undefined = $state();
	$effect(() => {
		const button = face?.closest('button');
		const strength = buttonFeedback(section);
		if (!button || strength === 'off') return;
		function pressed() {
			if (!button?.closest('[inert]')) deckFeedback(strength, 'key');
		}
		button.addEventListener('click', pressed);
		return () => button.removeEventListener('click', pressed);
	});
	const Mark = $derived(playback === 'pause' ? Pause : Play);
</script>

{#if Glyph || displayLabel}<span
		class="face"
		bind:this={face}
		data-button-style={style}
		class:inset-key={!!trim}
		data-button-finish={section?.buttonFinish}
		data-button-orientation={section?.buttonOrientation}
		data-key-engaged={engaged || undefined}
		data-star-lit={(section?.id === 'player-rating' && fill) || undefined}
		class:labeled={displayLabel}
		data-label-position={section?.labelPosition ?? 'below'}
		data-player-icon={icon}
		data-playback={playback}
		style:--button-face={section?.buttonColor}
		style:--button-icon={section?.buttonIconColor}
	>
		{#if Glyph}<span class="glyph" style:--glyph-size={glyphSize} aria-hidden="true">
				<Glyph size="100%" fill={fill ? 'currentColor' : 'none'} />
				{#if playback && icon !== 'default' && !paired}<span class="state"
						><Mark size="100%" fill="currentColor" /></span
					>{/if}
			</span>{/if}
		{#if displayLabel}<span class="caption">{section?.labelName?.trim() || label}</span>{/if}
	</span>{/if}

<style>
	.face {
		display: inline-flex;
		align-items: center;
		justify-content: center;
		gap: 0.3em;
		flex-wrap: wrap;
		width: fit-content;
		max-width: 100%;
		min-width: 0;
		vertical-align: middle;
	}
	.labeled {
		flex-direction: column;
		flex-wrap: nowrap;
	}
	.labeled[data-label-position='above'] .caption {
		order: -1;
	}
	.labeled .glyph {
		flex: none;
	}
	.glyph {
		display: block;
		position: relative;
		width: var(--glyph-size);
		max-width: 100%;
		aspect-ratio: 1 / 1;
		flex: 0 1 var(--glyph-size);
		color: var(--button-icon, currentColor);
	}
	.glyph > :global(svg),
	.state > :global(svg) {
		position: absolute;
		top: 0;
		left: 0;
		display: block;
		width: 100%;
		height: 100%;
	}
	.face[data-button-finish='silver'] { --finish-color: #b9c5ca; --finish-icon: #18252c; }
	.face[data-button-finish='graphite'] { --finish-color: #505c62; --finish-icon: #f2f5f6; }
	.face[data-button-finish='bronze'] { --finish-color: #8f5936; --finish-icon: #fff1dd; }
	.face[data-button-finish='gold'] { --finish-color: #cba85f; --finish-icon: #251a0a; }
	.face[data-button-finish='black'] { --finish-color: #272b2d; --finish-icon: #eef2f4; }
	.face:not([data-button-style='outline']) .glyph {
		box-sizing: border-box;
		border: 1px solid #151d21;
		color: var(--button-icon, var(--finish-icon, #f2f5ed));
		--key-material: var(--button-face, var(--finish-color));
		--key-highlight: color-mix(in srgb, var(--key-material), white 24%);
		--key-shadow: color-mix(in srgb, var(--key-material), black 30%);
		background: linear-gradient(
			155deg,
			var(--key-highlight, #606c70),
			var(--key-material, #333d42) 58%,
			var(--key-shadow, #263137)
		);
		box-shadow:
			inset 0 1px 1px #ffffff78,
			inset 0 -2px 2px #0008,
			0 1px 2px #0007;
	}
	/* Defaults for smaller controls. Keep the face inside the tile, including
	   the bezel and key travel, without shrinking the button's touch target. */
	.inset-key .glyph {
		margin: 2px 3px 4px;
	}
	.face[data-button-style='keycap']:not([data-button-finish]) {
		--finish-color: #26292c;
		--finish-icon: #f6efde;
	}
	.face[data-button-style='recessed']:not([data-button-finish]) {
		--finish-color: #303538;
		--finish-icon: #f5efd9;
	}
	.face[data-button-style='deck']:not([data-button-finish]) {
		--finish-color: #464c50;
		--finish-icon: #fff7e5;
	}
	.face[data-button-style='deck'] .glyph {
		border-radius: 17%;
	}
	.face[data-button-style='round'] .glyph {
		border-radius: 50%;
		--key-highlight: color-mix(in srgb, var(--key-material), white 36%);
		--key-shadow: color-mix(in srgb, var(--key-material), black 40%);
		background: radial-gradient(
			ellipse at 35% 20%,
			var(--key-highlight, #748388),
			var(--key-material, #435157) 55%,
			var(--key-shadow, #253037) 92%
		);
	}
	.face:is([data-button-style='rocker'], [data-button-style='bar']) .glyph {
		aspect-ratio: 1.65;
		border-radius: 12% / 20%;
		background: linear-gradient(
			180deg,
			var(--key-highlight, #687278) 0 12%,
			var(--key-material, #343d40) 16% 76%,
			var(--key-shadow, #192024) 83%
		);
	}
	.face:is([data-button-style='square'], [data-button-style='bar']) .glyph {
		border-radius: 1px;
	}
	.face[data-button-finish]:not([data-button-style='outline'], [data-button-style='piano'], [data-button-style='lit']) .glyph {
		background-image: url('./satin-grain.webp'),
			linear-gradient(160deg, var(--key-highlight), var(--key-material) 56%, var(--key-shadow));
		background-blend-mode: soft-light, normal;
	}
	.face[data-button-finish][data-button-style='round'] .glyph {
		background-image: conic-gradient(from 28deg, var(--key-material),
			var(--key-highlight) 18%, var(--key-material) 35%, var(--key-shadow) 48%,
			var(--key-highlight) 68%, var(--key-material) 84%, var(--key-material));
	}
	.face[data-button-finish='piano-black'] { --finish-color: #090b0d; --finish-icon: #ecefee; }
	.face[data-button-finish='piano-black']:not([data-button-style='outline'], [data-button-style='piano'], [data-button-style='lit']) .glyph {
		background: linear-gradient(158deg, var(--key-highlight), var(--key-material) 42%,
			var(--key-shadow) 45% 69%, var(--key-material) 91%, var(--key-highlight));
	}
	.face[data-button-style='piano'] .glyph {
		width: calc(var(--glyph-size) * 0.8);
		flex-basis: calc(var(--glyph-size) * 0.8);
		aspect-ratio: 0.8;
		border-radius: 4px;
		background: linear-gradient(180deg, var(--key-highlight, #65737a), var(--key-material, #3b474d) 15% 73%, var(--key-shadow, #172023) 78%);
		box-shadow: inset 0 1px 1px #ffffff7a, 0 3px 0 #0b1013, 0 4px 7px #0008;
	}
	.face[data-button-style='lit'] .glyph {
		border-radius: 36%;
		background: radial-gradient(ellipse at 40% 30%, var(--key-highlight, #e3edf1), var(--key-material, #789aa6) 65%, var(--key-shadow, #3b5665));
		box-shadow: inset 0 0 0 2px #d7f3ff65, 0 0 0 1px #879db680, 0 0 7px #abe1ef45;
	}
	.face[data-button-style='lit'][data-playback='pause'] .glyph {
		color: var(--button-icon, #d0fff7);
		background: radial-gradient(ellipse at 42% 28%, var(--button-face, #257685), #132e3d 75%);
	}
	.face[data-button-style='keycap'][data-button-style] .glyph {
		border-radius: 0.25rem 0.25rem 0.16rem 0.16rem;
		background: linear-gradient(175deg, var(--key-highlight, #737879), var(--key-material, #3b4140) 17% 81%, var(--key-shadow, #15191a) 86%);
		box-shadow: inset 0 1px 1px #fff7, inset 0 -4px 1px #0006, 0 3px 0 #131612, 0 5px 8px #0007;
	}
	.face[data-button-style='glass'][data-button-style] .glyph {
		border-radius: 999px;
		border-color: #d9e7ff45;
		background: linear-gradient(155deg, #d4e6fa40, var(--button-face, #2a374d84) 62%, #0d152ab9);
		color: var(--button-icon, #fffcf2);
		box-shadow: inset 0 1px 1px #e2f3ff5e, 0 2px 7px #0009;
	}
	.face[data-button-style='glass-round'][data-button-style] .glyph {
		border-radius: 50%;
		border-color: #e8effa55;
		background: radial-gradient(circle at 35% 20%, #eff8ff4d, var(--button-face, #33404ac4) 55%, #111b25e8);
		color: var(--button-icon, #fff);
		box-shadow: inset 0 1px 2px #ffffff70, inset 0 -2px 5px #0007, 0 2px 6px #0008;
	}
	.face[data-button-style='recessed'][data-button-style] .glyph {
		border-radius: 999px;
		border-color: #111516;
		background: linear-gradient(170deg, var(--key-highlight, #88908d), var(--key-material, #505956) 52%, var(--key-shadow, #242b2b));
		color: var(--button-icon, #f2f1e6);
		box-shadow: 0 0 0 2px #12191b, 0 1px 1px #a8b1ab75, inset 0 1px 2px #fff5, inset 0 -2px 3px #0009;
	}
	.face[data-button-style='recessed'][data-button-orientation='horizontal'] {
		/* Leave room for the bevel and the 2px travel of a pressed key. */
		box-sizing: border-box;
		padding: 3px 4px 5px;
	}
	.face[data-button-style='recessed'][data-playback] .glyph {
		border-color: #c8b992;
		color: var(--button-icon, #e9dcae);
	}
	.face[data-button-style='push']:not([data-button-finish]) {
		--finish-color: #cac6b9;
		--finish-icon: #292826;
	}
	.face[data-button-style='push'][data-button-style] .glyph {
		border-radius: 3px;
		border-color: #171613;
		background-color: var(--key-material);
		background-image: url('./satin-grain.webp'),
			linear-gradient(176deg, #fff7, #fff1 18%, transparent 48%, #0002 84%, #0007 86%, #0005);
		background-blend-mode: soft-light, normal;
		box-shadow: 0 2px 0 1px #171512, 0 3px 2px #000a, 0 0 0 1px #181713,
			inset 1px 1px 1px #fffb, inset -1px 0 1px #0004;
	}
	@media (prefers-reduced-motion: no-preference) {
		.face[data-button-style='push'] .glyph {
			transition: transform 85ms ease-out, box-shadow 85ms ease-out;
		}
	}
	.face[data-button-style][data-button-orientation='horizontal'] .glyph {
		aspect-ratio: 1.75;
	}
	.face[data-button-style][data-button-orientation='vertical'] .glyph {
		width: calc(var(--glyph-size) * 0.73);
		flex-basis: calc(var(--glyph-size) * 0.73);
		aspect-ratio: 0.73;
	}
	.face[data-button-orientation='horizontal'] .glyph > :global(svg),
	.face[data-button-orientation='vertical'] .glyph > :global(svg) {
		inset: 24% 23%;
		width: 54%;
		height: 52%;
	}
	.face[data-button-orientation] .caption {
		font: 700 0.64rem/1.1 ui-monospace, monospace;
		text-transform: uppercase;
		letter-spacing: 0.06em;
	}
	.face:not([data-button-style='outline']) .glyph > :global(svg) {
		top: 20%;
		left: 20%;
		width: 60%;
		height: 60%;
	}
	:global(button[aria-expanded='true']) .face:not([data-button-style='outline']) .glyph,
	:global(button[aria-pressed='true']) .face:not([data-button-style='outline']) .glyph,
	.face[data-key-engaged]:not([data-button-style='outline']) .glyph,
	:global(button:active) .face:not([data-button-style='outline']) .glyph {
		color: var(--button-icon, var(--finish-icon, var(--accent)));
		transform: translateY(2px);
		box-shadow: inset 0 2px 4px #000b, 0 0 0 1px #151d21;
	}
	/* A latched switch drops into its socket. The pilot light also identifies
	   a selected mode when the listener has chosen a custom icon colour. */
	:global(button[aria-pressed]) .face[data-button-style='push'] .glyph::after,
	:global(button[aria-pressed='true']) .face:not([data-button-style='outline']) .glyph::after,
	.face[data-star-lit]:not([data-button-style='outline']) .glyph::after {
		content: '';
		position: absolute;
		left: 37%;
		top: 7%;
		width: 26%;
		height: 7%;
		border-radius: 1px;
		background: #28251f;
		box-shadow: 0 1px #fff7;
	}
	:global(button[aria-pressed='true']) .face[data-button-style='push'] .glyph,
	:global(button:active) .face[data-button-style='push'] .glyph {
		box-shadow: inset 0 2px 4px #0007, 0 -1px 0 1px #151412, 0 0 0 1px #1d1913;
	}
	:global(button[aria-pressed='true']) .face:not([data-button-style='outline']) .glyph::after,
	:global(button) .face[data-star-lit]:not([data-button-style='outline']) .glyph::after {
		background: #ffca63;
		box-shadow: 0 0 0 1px #6b340c, 0 0 5px 1px #ff9312c9;
	}
	.state {
		position: absolute;
		right: -0.12em;
		bottom: -0.12em;
		width: 48%;
		aspect-ratio: 1;
		padding: 0.05em;
		border-radius: 50%;
		background: var(--bg);
		color: var(--text);
	}
	@supports not (aspect-ratio: 1) {
		/* Absolutely positioned SVGs cannot give the face an intrinsic height. */
		.glyph {
			height: var(--glyph-size);
		}
		.face[data-button-style='rocker'] .glyph,
		.face[data-button-style='bar'] .glyph {
			height: calc(var(--glyph-size) / 1.65);
		}
		.state {
			height: calc(var(--glyph-size) * 0.48);
		}
	}
	.caption {
		min-width: 0;
		font-size: 0.88em;
		line-height: 1.15;
		overflow-wrap: anywhere;
	}
</style>
