<script module lang="ts">
	// The playhead is at x=0 in every frame. Taper the final wavelength down
	// to a horizontal tangent so the moving wave meets the upcoming rail.
	const waveFrames = Array.from({ length: 9 }, (_, frame) => {
		const points: string[] = [];
		for (let x = -224; x <= 0; x += 2) {
			const t = Math.min(1, Math.max(0, (-x - 2) / 18));
			const amplitude = 5 * t * t * (3 - 2 * t);
			const y = 12 + amplitude * Math.sin(2 * Math.PI * (x / 20 - frame / 8));
			points.push(`${x} ${y.toFixed(2)}`);
		}
		return 'M' + points.join(' ');
	});
	const waveCycle = waveFrames.join(';');
</script>

<script lang="ts">
	import { tr, uiText } from '../i18n';
	import { controlColors } from './controlColors';
	import RotaryControl from './RotaryControl.svelte';
	import { untrack } from 'svelte';
	import { prefersReducedMotion } from 'svelte/motion';
	import type { Session } from '../connection';
	import type { Section } from '../boards/layout';
	import type { PlayerTrack } from '../player';
	import { trackWaveform } from './waveform';

	let {
		session,
		track,
		section,
		position,
		duration,
		bufferedRanges = [],
		playing,
		sample = false,
		rotary = false,
		onpreview,
		onseek
	}: {
		session: Session;
		track: PlayerTrack;
		section?: Section;
		position: number;
		duration: number;
		bufferedRanges?: readonly { start: number; end: number }[];
		playing: boolean;
		sample?: boolean;
		rotary?: boolean;
		onpreview?: (seconds: number | null) => void;
		onseek: (seconds: number) => void;
	} = $props();
	const colors = $derived(controlColors(section));
	const clip = $props.id();
	const style = $derived(rotary ? 'rotary' : section?.seekStyle ?? 'standard');
	const identity = $derived(
		JSON.stringify([session.serverUrl, session.userId, track.id, track.streamUrl])
	);
	let dragging = $state<number | null>(null),
		peaks = $state.raw<number[]>([]),
		unavailable = $state(false);
	const now = $derived(Math.min(Math.max(0, dragging ?? position), Math.max(0, duration)));
	const ratio = $derived(duration > 0 ? now / duration : 0);
	const elapsed = $derived(section?.showElapsed ?? true);
	const length = $derived(section?.showDuration ?? true);
	const remaining = $derived(section?.showRemaining ?? false);
	const stamp = (v: number) =>
		Math.floor(v / 60) + ':' + String(Math.floor(v % 60)).padStart(2, '0');
	const demo = Array.from({ length: 112 }, (_, i) =>
		Math.abs(Math.sin(i * 0.13) * Math.cos(i * 0.39) * 0.71 + Math.sin(i * 0.033) * 0.22)
	);
	const waveform = $derived(style === 'waveform' && peaks.length > 0);
	const trackPath = $derived(
		waveform
			? peaks
					.map((v, i) => {
						const height = Math.max(0.8, v * 11);
						return `M${(224 * (i + 0.5)) / peaks.length} ${12 - height}v${2 * height}`;
					})
					.join(' ')
			: 'M0 12H224'
	);
	$effect(() => {
		void identity;
		dragging = null;
		peaks = [];
		unavailable = false;
		if (style !== 'waveform') return;
		if (sample) {
			peaks = demo;
			return;
		}
		const controller = new AbortController();
		untrack(() => trackWaveform(session, track, controller.signal)).then(
			(data) => {
				if (!controller.signal.aborted) {
					peaks = data;
					unavailable = !data.length;
				}
			},
			() => {
				if (!controller.signal.aborted) unavailable = true;
			}
		);
		return () => controller.abort();
	});
	function scrub(value: number | null) {
		dragging = value;
		onpreview?.(value);
	}
	function finish(value: number) {
		scrub(null);
		if (!sample && duration > 0) onseek(value);
	}
</script>

<div
	class="progress" class:colored={!!colors}
	style:--control-face={colors?.face} style:--control-indicator={colors?.indicator}
	class:grid={!!section?.grid}
	class:timed={elapsed || length || remaining}
	data-seek-style={style}
	data-part="playback-bar"
	style:--fader-opacity={style === 'fader' ? (section?.faderOpacity ?? 100) + '%' : undefined}
>
	<div class="progress-inputs" class:rotary style:--dial-limit={section?.iconMode === 'fill'
		? 'min(var(--player-tile-width, 100cqw), var(--player-tile-height, 100cqh))'
		: (section?.knobSize ?? section?.iconSize ?? 38) + 'px'}>
		{#if rotary}
			{#key identity}
				<RotaryControl
					knobStyle={section?.knobStyle}
					haptics={sample ? 'off' : (section?.buttonHaptics ?? 'soft')}
					label={tr('Seek dial', '再生位置ダイヤル')}
					description={stamp(now) + ' / ' + stamp(duration)}
					max={duration}
					step={Math.min(1, duration || 1)}
					value={now}
					disabled={!duration || sample}
					onpreview={scrub}
					oncommit={finish}
					oncancel={() => scrub(null)}
				/>
			{/key}
		{:else}
		<div class="rail">
			<div class="drawing" aria-hidden="true">
				<svg viewBox="0 0 224 24" preserveAspectRatio="none">
					<defs>
						<path
							id={clip + '-track'}
							d={trackPath}
							class:line={!waveform && style !== 'animated'}
						/>
						<clipPath id={clip + '-played'}><rect width={224 * ratio} height="24" /></clipPath>
						<clipPath id={clip + '-upcoming'}
							><rect x={224 * ratio} width={224 * (1 - ratio)} height="24" /></clipPath
						>
						{#if duration > 0 && bufferedRanges.length}
							<clipPath id={clip + '-buffered'}>
								{#each bufferedRanges as { start, end }, index (index)}
									{#if Number.isFinite(start) && Number.isFinite(end) && end > start}
										<rect
											x={(224 * start) / duration}
											width={(224 * (end - start)) / duration}
											height="24"
										/>
									{/if}
								{/each}
							</clipPath>
						{/if}
					</defs>
					<g clip-path={'url(#' + clip + '-upcoming)'}>
						<use href={'#' + clip + '-track'} class="unplayed" />
						{#if duration > 0 && bufferedRanges.length}
							<use
								href={'#' + clip + '-track'}
								class="buffered"
								clip-path={'url(#' + clip + '-buffered)'}
							/>
						{/if}
					</g>
					<g clip-path={'url(#' + clip + '-played)'}>
						{#if style === 'animated'}
							<path class="played wave" d={waveFrames[0]} transform={`translate(${224 * ratio} 0)`}>
								{#if playing && !prefersReducedMotion.current}
									<animate attributeName="d" values={waveCycle} dur="1s" repeatCount="indefinite" />
								{/if}
							</path>
						{:else}
							<use href={'#' + clip + '-track'} class="played" />
						{/if}
					</g>
				</svg>
				{#if style !== 'animated'}<span class="thumb" style:left={ratio * 100 + '%'}></span>{/if}
			</div>
			<input
				type="range"
				aria-label={uiText('Playback position')}
				min="0"
				max={duration || 0}
				step="0.1"
				value={now}
				disabled={!duration || sample}
				aria-valuetext={stamp(now) + ' of ' + stamp(duration)}
				oninput={(e) => scrub(Number(e.currentTarget.value))}
				onchange={(e) => finish(Number(e.currentTarget.value))}
				onpointercancel={() => scrub(null)}
			/>
		</div>
		{/if}
	</div>
	{#if elapsed || length || remaining}<div class="times">
			{#if elapsed}<time aria-label={uiText('Elapsed time')}>{stamp(now)}</time>{/if}
			<span></span>
			{#if remaining}<time aria-label={uiText('Time remaining')}
					>−{stamp(Math.max(0, duration - now))}</time
				>{/if}
			{#if length}<time aria-label={uiText('Track length')}>{stamp(duration)}</time>{/if}
		</div>{/if}
	{#if style === 'waveform' && unavailable}<small class="unavailable"
			>{uiText('Waveform unavailable')}</small
		>{/if}
</div>

<style>
	.progress {
		width: 100%;
		min-width: 0;
		color: var(--accent);
	}
	.progress-inputs.rotary {
		display: grid;
		justify-items: center;
		column-gap: 0.65rem;
		align-items: center;
		--rotary-size: var(--dial-limit);
	}
	.grid .progress-inputs.rotary {
		--rotary-size: max(4px, min(var(--player-tile-width), calc(var(--player-tile-height) - 2 * var(--field-padding, 0px)), var(--dial-limit)));
	}
	.grid.timed .progress-inputs.rotary {
		--rotary-size: max(4px, min(var(--player-tile-width), calc(var(--player-tile-height) - 2 * var(--field-padding, 0px) - 0.9rem), var(--dial-limit)));
	}
	.rail {
		--thumb-size: 10px;
		position: relative;
		height: clamp(24px, calc(var(--app-viewport-height) * 0.034), 34px);
		display: flex;
		align-items: center;
	}
	.grid.timed .rail {
		max-height: max(4px, calc(var(--player-tile-height) - 2 * var(--field-padding, 0px) - 0.9rem));
	}
	.rail:has(input:focus-visible) {
		outline: 2px solid var(--accent);
		outline-offset: -2px;
		border-radius: 6px;
	}
	.rail input {
		position: absolute;
		top: 0;
		left: 0;
		margin: 0;
		width: 100%;
		height: 100%;
		opacity: 0;
		cursor: pointer;
		padding: 0;
		appearance: none;
		border: 0;
		background: transparent;
	}
	.rail input::-webkit-slider-thumb {
		appearance: none;
		width: var(--thumb-size);
		height: var(--thumb-size);
	}
	.rail input::-moz-range-thumb {
		width: var(--thumb-size);
		height: var(--thumb-size);
		border: 0;
	}
	.drawing {
		position: absolute;
		top: 0;
		bottom: 0;
		left: calc(var(--thumb-size) / 2);
		right: calc(var(--thumb-size) / 2);
		display: flex;
		align-items: center;
		pointer-events: none;
	}
	.thumb {
		position: absolute;
		top: 50%;
		width: var(--thumb-size);
		height: var(--thumb-size);
		border-radius: 50%;
		transform: translate(-50%, -50%);
		background: currentColor;
	}
	svg {
		width: 100%;
		height: min(100%, 24px);
		overflow: hidden;
		fill: none;
		stroke-width: 1.6;
		stroke-linecap: round;
	}
	.line {
		vector-effect: non-scaling-stroke;
		stroke-width: 4px;
	}
	.buffered {
		stroke: currentColor;
		stroke-opacity: 0.55;
	}
	.played {
		stroke: currentColor;
	}
	.unplayed {
		stroke: var(--text);
		stroke-opacity: 0.33;
	}
	.times {
		display: flex;
		align-items: center;
		gap: 0.65em;
		color: var(--muted);
		font-variant-numeric: tabular-nums;
		font-size: 0.78rem;
		line-height: 1.15;
	}
	.times span {
		flex: 1;
	}
	.unavailable {
		display: block;
		color: var(--muted);
		font-size: 0.7rem;
	}
	.progress[data-seek-style='glow'] .rail { --thumb-size: 14px; }
	.progress[data-seek-style='glow'] .line { stroke-width: 2px; }
	.progress[data-seek-style='glow'] .played {
		stroke: var(--control-indicator, var(--accent));
		filter: drop-shadow(0 0 3px var(--control-indicator, var(--accent)));
	}
	.progress[data-seek-style='glow'] .thumb {
		background: var(--control-indicator, var(--accent));
		border: 2px solid #f7f8f4;
		box-shadow: 0 0 8px var(--control-indicator, var(--accent)), 0 1px 3px #000a;
	}
	.progress[data-seek-style='lcd'] {
		box-sizing: border-box;
		padding: 0.2rem 0.55rem;
		border: 2px solid #222927;
		border-radius: 0.35rem;
		background: linear-gradient(165deg, #b9c2a3, #8e9c80);
		color: #243b30;
		box-shadow: inset 0 2px 5px #293b2b80, 0 1px 1px #fff5;
	}
	.progress[data-seek-style='lcd'] .rail { --thumb-size: 8px; }
	.progress[data-seek-style='lcd'] .line { stroke-width: 3px; }
	.progress[data-seek-style='lcd'] .unplayed { stroke: #4a5b49; stroke-opacity: 0.35; }
	.progress[data-seek-style='lcd'] .times {
		color: #243b30;
		font: 600 0.78rem/1.15 ui-monospace, monospace;
	}
	.progress[data-seek-style='lcd'] .thumb { background: var(--control-indicator, #263d30); }
	.progress[data-seek-style='meter'] {
		padding-inline: 0.45rem;
		border-radius: 0.3rem;
		background: #10191f;
		color: #9be8d9;
		box-shadow: inset 0 0 0 1px #667d8685, inset 0 1px 4px #0009;
	}
	.progress[data-seek-style='meter'] .line {
		stroke-width: 7px;
		stroke-dasharray: 4 2;
		stroke-linecap: butt;
	}
	.progress[data-seek-style='meter'] .unplayed { stroke: var(--control-face, #63858a); }
	.progress[data-seek-style='meter'] .times { color: #b4d2d3; font-family: ui-monospace, monospace; }
	.progress[data-seek-style='fader'] {
		box-sizing: border-box;
		padding: 2px 7px;
		border-radius: 6px;
		color: #c9d4d8;
		background: linear-gradient(
			color-mix(in srgb, #262e32 var(--fader-opacity), transparent),
			color-mix(in srgb, #171e22 var(--fader-opacity), transparent)
		);
		box-shadow: inset 0 1px 0 color-mix(in srgb, #ffffff40 var(--fader-opacity), transparent);
	}
	.progress[data-seek-style='fader'] .rail {
		--thumb-size: 23px;
		--slot-height: min(11px, 54%);
		height: clamp(32px, calc(var(--app-viewport-height) * 0.042), 40px);
	}
	.progress[data-seek-style='fader'] .drawing::before {
		content: '';
		position: absolute;
		top: 50%;
		inset-inline: calc(1px - var(--thumb-size) / 2);
		height: var(--slot-height);
		transform: translateY(-50%);
		border-radius: 3px;
		background: linear-gradient(#191c1d, #101314 56%, #313638);
		box-shadow: inset 0 2px 2px #050707b3, 0 1px 0 #ffffff55;
	}
	.progress[data-seek-style='fader'] .drawing::after {
		content: '';
		position: absolute;
		inset: auto 0 calc(50% + var(--slot-height) / 2 + 2px);
		height: 3px;
		background: repeating-linear-gradient(90deg, currentColor 0 1px, transparent 1px 5%);
		opacity: .65;
	}
	.progress[data-seek-style='fader'] .drawing svg {
		position: relative;
		opacity: .55;
	}
	.progress[data-seek-style='fader'] .drawing .line {
		stroke-width: 2px;
	}
	.progress[data-seek-style='fader'] .thumb {
		box-sizing: border-box;
		height: min(26px, 100%);
		z-index: 1;
		border: 1px solid #485051;
		border-radius: 2px;
		background: linear-gradient(90deg, #d9deda, #919b9d 9%, #687477 20%, #cbd1ce 37%,
			#b8c1bf 61%, #414b4f 70%, #677276 83%, #cdd3d0 97%);
		box-shadow: inset 0 1px #f0f3ed, inset 0 -1px #727c7c, 1px 2px 2px #11191b85;
	}
	.progress[data-seek-style='fader'] .thumb::before {
		content: '';
		position: absolute;
		inset: 0 25% 2px;
		transform: translateY(-1px);
		border-radius: 1px;
		background: linear-gradient(90deg, transparent 40%, #323a3e 43% 53%, #e1e6e2 58%, transparent 64%),
			linear-gradient(125deg, #d4d9d6, #a1acaf 67%, #909a9d);
		box-shadow: inset 1px 1px #f0f3edbb, inset -1px -1px #627075;
	}
	.progress[data-seek-style='fader'] .times {
		color: color-mix(in srgb, #e0e6e8 var(--fader-opacity), var(--text));
	}
	@supports (color: color-mix(in srgb, black, white)) {
		.progress[data-seek-style='fader'] .unplayed {
			stroke: color-mix(
				in srgb,
				#626f76 var(--fader-opacity),
				color-mix(in srgb, var(--text) 43%, transparent)
			);
			stroke-opacity: 1;
		}
	}
	.progress.colored { --control-dial-background: var(--control-face); }
	.progress.colored .unplayed {
		stroke: var(--control-face);
		stroke-opacity: 1;
	}
	.colored .buffered {
		stroke: var(--control-indicator);
		stroke-opacity: 1;
	}
	@supports (color: color-mix(in srgb, black, white)) {
		.colored .buffered {
			stroke: color-mix(in srgb, var(--control-indicator) 45%, var(--control-face));
		}
	}
	.colored .played {
		stroke: var(--control-indicator);
		filter: drop-shadow(0 1px 0 var(--control-face)) drop-shadow(0 -1px 0 var(--control-face));
	}
	.colored .thumb {
		background: var(--control-indicator);
		outline: 1px solid var(--control-face);
	}
	.progress.colored[data-seek-style='fader'] .drawing::before { background: var(--control-face); }
	.progress.colored[data-seek-style='fader'] .thumb {
		background: var(--control-indicator);
	}
	.progress.colored[data-seek-style='fader'] .thumb::before {
		background: linear-gradient(90deg, transparent 43%, var(--control-face) 44% 53%, transparent 54%);
	}
</style>
