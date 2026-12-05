<script module lang="ts">
	let playingSample: HTMLAudioElement | undefined;
</script>

<script lang="ts">
	import { onDestroy } from 'svelte';
	import { Play, Pause } from '@lucide/svelte';
	import { get } from 'svelte/store';
	import { player } from '../player';
	import { tr } from '../i18n';
	import { trackDuration } from './TrackRow.svelte';
	let {
		src,
		title,
		label,
		audio = $bindable(),
		onplaying,
		onintent,
		onerror
	}: {
		src: string;
		title: string;
		label: string;
		audio?: HTMLAudioElement;
		onplaying?: () => void;
		onintent?: () => void;
		onerror: () => void;
	} = $props();
	let paused = $state(true),
		position = $state(0),
		duration = $state(0),
		seekEnd = $state(0);
	function started() {
		if (!audio || document.hidden) {
			audio?.pause();
			return;
		}
		if (playingSample && playingSample !== audio) playingSample.pause();
		playingSample = audio;
		if (get(player).playing) void player.setPlaying(false).catch(() => audio?.pause());
		onplaying?.();
	}
	$effect(() => {
		if (paused) return;
		let last = get(player).playing;
		return player.subscribe((state) => {
			if (state.playing && !last) audio?.pause();
			last = state.playing;
		});
	});
	onDestroy(() => {
		audio?.pause();
		if (playingSample === audio) playingSample = undefined;
	});
	function timing() {
		if (!audio) return;
		const ranges = audio.seekable;
		duration = Math.min(
			30,
			Number.isFinite(audio.duration)
				? audio.duration
				: ranges.length
					? ranges.end(ranges.length - 1)
					: 0
		);
		seekEnd = ranges.length ? Math.min(duration, ranges.end(ranges.length - 1)) : 0;
		position = Math.min(30, audio.currentTime);
		if (position >= 30 && !audio.paused) audio.pause();
	}
	function seek(value: number) {
		if (!audio || !Number.isFinite(value)) return;
		const ranges = audio.seekable;
		for (let i = 0; i < ranges.length; i++) {
			if (value >= ranges.start(i) && value <= ranges.end(i)) {
				audio.currentTime = Math.min(value, duration);
				timing();
				return;
			}
		}
	}
	async function toggle() {
		if (!audio || document.hidden) return;
		if (!audio.paused) {
			audio.pause();
			return;
		}
		onintent?.();
		if (audio.ended || audio.currentTime >= 30) audio.currentTime = 0;
		try {
			await audio.play();
		} catch {
			onerror();
		}
	}
</script>

<svelte:document
	onvisibilitychange={() => {
		if (document.hidden) audio?.pause();
	}}
/>
<div class="transport" role="group" aria-label={tr('Preview controls','試聴コントロール')}>
	<button
		class="icon-button"
		aria-label={paused ? tr('Play sample', '試聴を再生') : tr('Pause sample', '試聴を一時停止')}
		onclick={toggle}
	>
		{#if paused}<Play size={19} />{:else}<Pause size={19} />{/if}
	</button>
	<div class="timeline">
		<strong>{title}</strong>
		<input
			type="range"
			aria-label={tr('Sample position', '試聴位置')}
			min="0"
			max={seekEnd || duration || 30}
			step="0.1"
			value={position}
			disabled={seekEnd <= 0}
			oninput={(e) => seek(e.currentTarget.valueAsNumber)}
		/>
		<small>{trackDuration(position)} / {duration ? trackDuration(duration) : '–:––'}</small>
	</div>
	<audio
		bind:this={audio}
		preload="metadata"
		{src}
		onplaying={() => {
			paused = false;
			started();
		}}
		onpause={() => (paused = true)}
		onended={() => (paused = true)}
		onloadedmetadata={timing}
		onprogress={timing}
		ondurationchange={timing}
		ontimeupdate={timing}
		{onerror}
		aria-label={label}
	></audio>
</div>

<style>
	.transport {
		display: flex;
		gap: 0.65rem;
		align-items: center;
		width: 100%;
		min-width: 0;
		padding: 0.65rem;
		border-radius: var(--radius, 0.75rem);
		background: var(--surface);
		color: var(--text);
	}
	.timeline {
		display: grid;
		flex: 1;
		min-width: 0;
	}
	strong {
		overflow-wrap: anywhere;
	}
	.timeline input {
		width: 100%;
		min-height: 28px;
		margin: 0;
		padding: 0;
		accent-color: var(--accent);
	}
	small {
		color: var(--muted);
		font-variant-numeric: tabular-nums;
	}
</style>
