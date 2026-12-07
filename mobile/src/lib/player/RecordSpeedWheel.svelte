<script lang="ts">
	import { onDestroy } from 'svelte';
	import { SvelteSet } from 'svelte/reactivity';
	import { uiText } from '../i18n';
	import type { RecordSpeed } from '../boards/layout';
	import { defaultRecordRpm, minRecordRpm, maxRecordRpm } from './layout';

	let { value, onchange }: { value: RecordSpeed; onchange: (speed: RecordSpeed) => void } = $props();
	const id = $props.id();
	const whole = Array.from({ length: maxRecordRpm - minRecordRpm + 1 }, (_, i) => minRecordRpm + i);
	const speeds = $derived.by((): RecordSpeed[] => {
		const numbers = new SvelteSet([...whole, defaultRecordRpm]);
		if (typeof value === 'number') numbers.add(value);
		return [...Array.from(numbers).sort((a, b) => a - b), 'ludicrous'];
	});
	function caption(speed: RecordSpeed) {
		if (speed === 'ludicrous') return uiText('Ludicrous');
		return (speed === defaultRecordRpm ? '33⅓' : speed) + ' RPM';
	}

	let wheel: HTMLDivElement;
	let height = $state(0);
	let pending: ReturnType<typeof setTimeout> | undefined;
	const selected = $derived(speeds.indexOf(value));

	$effect(() => {
		if (height) wheel.scrollTop = selected * (height / 3);
	});
	function settle() {
		clearTimeout(pending);
		pending = undefined;
		if (!height) return;
		const index = Math.max(0, Math.min(speeds.length - 1, Math.round(wheel.scrollTop / (height / 3))));
		if (speeds[index] !== value) onchange(speeds[index]);
	}
	function scrolling() {
		clearTimeout(pending);
		pending = setTimeout(settle, 150);
	}
	function choose(index: number) {
		clearTimeout(pending);
		pending = undefined;
		const next = Math.max(0, Math.min(index, speeds.length - 1));
		wheel.scrollTop = next * (height / 3);
		if (speeds[next] !== value) onchange(speeds[next]);
	}
	function keydown(event: KeyboardEvent) {
		const delta: Record<string, number> = { ArrowUp: -1, ArrowDown: 1, PageUp: -5, PageDown: 5 };
		if (event.key === 'Home') choose(0);
		else if (event.key === 'End') choose(speeds.length - 1);
		else if (Object.hasOwn(delta, event.key)) choose(selected + delta[event.key]);
		else return;
		event.preventDefault();
	}
	onDestroy(() => clearTimeout(pending));
</script>

<svelte:window onpointerdowncapture={(e) => {
	if (pending && e.target instanceof Node && !wheel.contains(e.target)) settle();
}} />

<div class="speed-field">
	<span id={id}>{uiText('Record speed (RPM)')}</span>
	<div class="frame">
		<div class="wheel" bind:this={wheel} bind:clientHeight={height}
			role="listbox" aria-labelledby={id} aria-activedescendant={id + '-' + selected}
			tabindex="0" onkeydown={keydown} onscroll={scrolling} onblur={() => { if (pending) settle(); }}>
			{#each speeds as speed, i (speed)}
				<button type="button" role="option" tabindex="-1" id={id + '-' + i} aria-selected={speed === value}
					onclick={() => { wheel.focus({ preventScroll: true }); choose(i); }}>{caption(speed)}</button>
			{/each}
		</div>
	</div>
</div>

<style>
	.speed-field { display: grid; align-content: start; gap: .25rem; }
	.frame {
		--row: 44px;
		position: relative;
		border: 1px solid var(--line);
		border-radius: .75rem;
		background: var(--surface);
		overflow: hidden;
	}
	.frame::before {
		content: '';
		position: absolute;
		inset: var(--row) .25rem;
		border-radius: .45rem;
		background: color-mix(in srgb, var(--accent) 13%, transparent);
		pointer-events: none;
	}
	.frame:focus-within { outline: 2px solid var(--accent); }
	.wheel {
		position: relative;
		height: calc(3 * var(--row));
		overflow-y: auto;
		scroll-snap-type: y mandatory;
		overscroll-behavior-y: contain;
		scrollbar-width: none;
		font-variant-numeric: tabular-nums;
		outline: none;
	}
	.wheel::-webkit-scrollbar { display: none; }
	.wheel::before, .wheel::after { content: ''; display: block; height: var(--row); }
	[role='option'] {
		display: grid;
		place-items: center;
		width: 100%;
		padding: 0;
		border: 0;
		background: transparent;
		font: inherit;
		height: var(--row);
		scroll-snap-align: center;
		color: var(--muted);
		cursor: pointer;
	}
	[aria-selected='true'] { color: var(--text); font-weight: 650; }
</style>
