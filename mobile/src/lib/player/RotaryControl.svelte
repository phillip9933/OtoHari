<script lang="ts">
	import type { Snippet } from 'svelte';
	import type { Section } from '../boards/layout';
	import { deckFeedback } from './deckFeedback';
	let {
		label,
		description,
		max,
		step = 1,
		value,
		disabled = false,
		onpreview,
		oncommit,
		oncancel,
		knobStyle,
		haptics = 'off',
		face
	}: {
		label: string;
		description: string;
		max: number;
		step?: number;
		value: number;
		disabled?: boolean;
		onpreview?: (value: number) => void;
		oncommit: (value: number) => void;
		oncancel?: () => void;
		knobStyle?: Section['knobStyle'];
		haptics?: Section['buttonHaptics'];
		face?: Snippet;
	} = $props();

	let drag:
		| { pointerId: number; angle: number; rotation: number; start: number; lastTick: number }
		| undefined;
	const sweep = 270;
	const clamp = (amount: number, upper: number) => Math.max(0, Math.min(upper, amount));
	const rotation = $derived((max > 0 ? clamp(value / max, 1) : 0) * sweep);
	const angle = $derived(rotation - sweep / 2);

	// A quarter turn crosses six physical detents regardless of a track's duration.
	const detentDegrees = 15;
	function tick() {
		if (haptics !== 'off') deckFeedback(haptics, 'dial');
	}

	function pointerAngle(event: PointerEvent, input: HTMLInputElement) {
		const rect = input.getBoundingClientRect();
		const x = event.clientX - (rect.left + rect.width / 2);
		const y = event.clientY - (rect.top + rect.height / 2);
		return Math.hypot(x, y) < 3 ? undefined : Math.atan2(x, -y) * (180 / Math.PI);
	}

	function start(event: PointerEvent) {
		if (disabled || event.button !== 0 || !event.isPrimary) return;
		const input = event.currentTarget as HTMLInputElement;
		const at = pointerAngle(event, input);
		event.preventDefault();
		if (at === undefined) return;
		input.focus({ preventScroll: true });
		input.setPointerCapture(event.pointerId);
		drag = {
			pointerId: event.pointerId,
			angle: at,
			rotation,
			start: value,
			lastTick: Math.round(rotation / detentDegrees)
		};
	}

	function move(event: PointerEvent) {
		if (!drag || drag.pointerId !== event.pointerId) return;
		const at = pointerAngle(event, event.currentTarget as HTMLInputElement);
		if (at === undefined) return;
		const delta = ((at - drag.angle + 540) % 360) - 180;
		drag.angle = at;
		drag.rotation = clamp(drag.rotation + delta, sweep);
		const notch = Math.round(drag.rotation / detentDegrees);
		if (notch !== drag.lastTick) {
			drag.lastTick = notch;
			tick();
		}
		onpreview?.(nextValue());
	}

	function nextValue() {
		return clamp(Math.round((((drag?.rotation ?? 0) / sweep) * max) / step) * step, max);
	}

	function finish(event: PointerEvent, commit = false) {
		if (!drag || drag.pointerId !== event.pointerId) return;
		const next = nextValue();
		const changed = Math.abs(next - drag.start) >= step / 2;
		drag = undefined;
		if (commit && changed) oncommit(next);
		else oncancel?.();
	}
</script>

<span
	class="knob"
	class:wheel={!!face}
	data-knob-style={knobStyle}
	style:--needle-angle={angle + 'deg'}
	style:--knob-progress={rotation + 'deg'}
	data-part="rotary-control"
>
	{#if knobStyle === 'listening-room'}
		<svg class="scale" viewBox="0 0 100 100" aria-hidden="true">
			{#each Array.from({ length: 11 }, (_, i) => i * 27 - 135) as tickAngle (tickAngle)}
				<circle cx="50" cy="5" r="2" transform={'rotate(' + tickAngle + ' 50 50)'} />
			{/each}
		</svg>
	{/if}
	<span class="knob-face" aria-hidden="true">
		{#if face}{@render face()}{/if}
		<span class="needle"></span>
	</span>
	<input
		type="range"
		min="0"
		{max}
		{step}
		{value}
		{disabled}
		aria-label={label}
		aria-valuetext={description}
		onpointerdown={start}
		onpointermove={move}
		onpointerup={(event) => finish(event, true)}
		onpointercancel={finish}
		onlostpointercapture={finish}
		onchange={(event) => {
			tick();
			oncommit(Number(event.currentTarget.value));
		}}
	/>
</span>

<style>
	.knob {
		width: var(--rotary-size, 48px);
		max-width: 100%;
		aspect-ratio: 1;
		display: grid;
		place-items: center;
		position: relative;
		border-radius: 50%;
		background: repeating-conic-gradient(from 223deg, #c5ba9f 0deg 2deg, transparent 2deg 15deg)
			50% 50% / 100% 100%;
	}
	.knob:not(.wheel)::after {
		content: '';
		position: absolute;
		inset: 84% 24% 0;
		background: var(--panel, var(--bg));
		border-radius: 50% 50% 40% 40%;
	}
	.knob-face {
		position: relative;
		z-index: 1;
		width: 80%;
		aspect-ratio: 1;
		display: grid;
		place-items: center;
		border: 1px solid #cbbd9d;
		border-radius: 50%;
		box-shadow:
			0 2px 3px #0008,
			inset 0 0 0 2px #30271b88;
		transform: rotate(var(--needle-angle));
		background: var(--control-dial-background, conic-gradient(#9a8e77, #e3d6b9, #777363, #d0c5a8, #9a8e77));
	}
	.knob-face .needle {
		position: absolute;
		inset: 6% 46% 69%;
		border-radius: 4px;
		background: var(--control-indicator, #282316);
	}
	.knob[data-knob-style='listening-room'] {
		--dial-body: var(--control-face, #2c302b);
		--dial-mark: var(--control-indicator, var(--accent, #b6ed68));
		background: none;
	}
	.knob[data-knob-style='listening-room']::after { content: none; }
	.scale {
		position: absolute;
		inset: 0;
		width: 100%;
		height: 100%;
		fill: var(--dial-mark);
	}
	.knob[data-knob-style='listening-room'] .knob-face {
		width: 76%;
		border-color: #141713;
		background:
			radial-gradient(closest-side, transparent 63%, #0004 68%, transparent 71%),
			radial-gradient(closest-side at 40% 35%, #ffffff15, transparent 90%) center / 70% 70% no-repeat,
			radial-gradient(closest-side, var(--dial-body) 68%, transparent 72%),
			repeating-conic-gradient(var(--dial-body) 0deg 3deg, #0b0d0b 4deg 6deg);
		box-shadow: 0 2px 3px #0008, inset 0 0 0 1px #ffffff12;
	}
	.knob[data-knob-style='listening-room'] .needle {
		inset: 8% 45% 66%;
		background: var(--dial-mark);
		box-shadow: 0 0 2px var(--dial-mark);
	}
	.knob input {
		position: absolute;
		z-index: 2;
		inset: 0;
		width: 100%;
		height: 100%;
		padding: 0;
		margin: 0;
		opacity: 0;
		cursor: grab;
		touch-action: none;
	}
	.knob input:active {
		cursor: grabbing;
	}
	.knob:has(:focus-visible) {
		outline: 2px solid var(--accent);
		outline-offset: 2px;
	}
	.knob:has(:disabled) {
		opacity: 0.65;
	}
</style>
