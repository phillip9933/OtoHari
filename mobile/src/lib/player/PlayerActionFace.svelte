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
	const gridRoom = $derived(
		`max(0px,min(calc((var(--player-tile-width, 100cqw) - 2 * var(--field-padding, 0px)) / var(--grid-group-count, 1)), calc(var(--player-tile-height, 100cqh) - 2 * var(--field-padding, 0px) - ${displayLabel ? '1.6em' : '0px'})))`
	);
	const style = $derived(section?.buttonStyle ?? 'outline');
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
		data-button-finish={section?.buttonFinish}
		data-key-engaged={engaged || undefined}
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
	.face[data-button-finish]:not([data-button-style='outline']) .glyph {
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
	.face[data-button-finish='piano-black']:not([data-button-style='outline']) .glyph {
		background: linear-gradient(158deg, var(--key-highlight), var(--key-material) 42%,
			var(--key-shadow) 45% 69%, var(--key-material) 91%, var(--key-highlight));
	}
	.face:not([data-button-style='outline']) .glyph > :global(svg) {
		top: 20%;
		left: 20%;
		width: 60%;
		height: 60%;
	}
	:global(button[aria-pressed='true']) .face:not([data-button-style='outline']) .glyph,
	.face[data-key-engaged]:not([data-button-style='outline']) .glyph,
	:global(button:active) .face:not([data-button-style='outline']) .glyph {
		color: var(--button-icon, var(--finish-icon, var(--accent)));
		transform: translateY(2px);
		box-shadow: inset 0 2px 4px #000b, 0 0 0 1px #151d21;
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
