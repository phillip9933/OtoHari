<script lang="ts">
	import {
		Activity,
		AudioLines,
		ChevronDown,
		Disc3,
		Gauge,
		Info,
		Library,
		ListMusic,
		ListPlus,
		Pencil,
		Radio,
		SlidersHorizontal,
		Smartphone,
		UserRound
	} from '@lucide/svelte';
	import { tr, uiText } from '../i18n';
	import { Capacitor } from '@capacitor/core';
	import { interfacePreferences, setInterface } from '../appearance/interface';
	import type { Session } from '../connection';
	import type { PlayerTrack, SleepTimerState } from '../player';
	import { canSeedSoundMix } from '../catalog/soundMix';
	import type { Credit } from './related';
	import PlayerSheet from './PlayerSheet.svelte';
	import SleepTimer from './SleepTimer.svelte';
	import SoundSettings from './SoundSettings.svelte';
	import SongTransitionSettings from './SongTransitionSettings.svelte';
	import TrackTools from './TrackTools.svelte';

	let {
		session,
		track,
		timer,
		rotary,
		showSpeed,
		showFades,
		showEqualizer,
		visualizing,
		onvisualizer,
		onsimilar,
		onopen,
		oncredit,
		onsettings,
		oncollapse
	}: {
		session: Session;
		track: PlayerTrack;
		timer?: SleepTimerState | null;
		rotary: boolean;
		showSpeed: boolean;
		showFades: boolean;
		showEqualizer: boolean;
		visualizing: boolean;
		onvisualizer: () => void;
		onsimilar?: () => void;
		onopen: (view: 'sound-mix' | 'signal' | 'details' | 'equalizer') => void;
		oncredit?: (kind: Credit, control: HTMLElement) => void;
		onsettings?: () => void;
		oncollapse: () => void;
	} = $props();
	const group = $props.id();
	let settings = $state<'speed' | 'fades' | null>(null);
</script>

<div class="actions-menu">
	<header>
		<strong>{track.title}</strong>{#if track.artist}<span>{track.artist}</span>{/if}
	</header>
	<div class="rows">
		<button onclick={() => onopen('details')}><Info />{uiText('Track details')}</button>
		{#if canSeedSoundMix(track)}<button onclick={() => onopen('sound-mix')}
				><Radio />{uiText('Track Radio')}</button
			>{/if}
		{#if onsimilar}<button onclick={onsimilar}><ListPlus />{uiText('Find similar tracks')}</button>{/if}
	</div>
	<details name={group}>
		<summary><Library />{uiText('Library actions')}<ChevronDown class="disclosure" /></summary>
		<div class="rows">
			{#key track.id}<TrackTools
					{session}
					{track}
					mode="actions"
					fields={['player-favorite', 'player-playlist', 'player-download', 'player-rating']}
				/>{/key}
			{#if oncredit && track.artist}<button onclick={(e) => oncredit?.('artist', e.currentTarget)}
					><UserRound />{uiText('Go to artist')}</button
				>{/if}
			{#if oncredit && track.album}<button onclick={(e) => oncredit?.('album', e.currentTarget)}
					><Disc3 />{uiText('Go to album')}</button
				>{/if}
		</div>
	</details>
	<details name={group}>
		<summary
			><SlidersHorizontal />{uiText('Playback options')}<ChevronDown class="disclosure" /></summary
		>
		<div class="rows">
			<button aria-pressed={visualizing} onclick={onvisualizer}
				><AudioLines />{tr('Playback visualizer', '再生ビジュアライザー')}</button
			>
			<button onclick={() => onopen('signal')}><Activity />{tr('Signal path', '信号経路')}</button>
			<SleepTimer {timer} />
			{#if showSpeed}<button onclick={() => (settings = 'speed')}
					><Gauge />{uiText('Playback speed')}</button
				>{/if}
			{#if showFades && session.userId}<button onclick={() => (settings = 'fades')}
					><ListMusic />{tr('Fades for this song', 'この曲のフェード')}</button
				>{/if}
			{#if showEqualizer}<button onclick={() => onopen('equalizer')}
					><SlidersHorizontal />{uiText('Equalizer')}</button
				>{/if}
		</div>
	</details>
	<section>
		<h3>{uiText('Now Playing')}</h3>
		<div class="rows">
			{#if onsettings}<button onclick={onsettings}><Pencil />{uiText('Edit player layout')}</button
				>{/if}
			{#if Capacitor.isNativePlatform()}
				<label class="screen-on">
					<Smartphone aria-hidden="true" />
					<span>{uiText('Keep screen on')}</span>
					<input
						type="checkbox"
						role="switch"
						checked={$interfacePreferences.keepScreenOn}
						onchange={(event) => setInterface({ keepScreenOn: event.currentTarget.checked })}
					/>
				</label>
			{/if}
			<button onclick={oncollapse}><ChevronDown />{uiText('Close player')}</button>
		</div>
	</section>
</div>
{#if settings}
	<PlayerSheet
		title={settings === 'speed'
			? uiText('Playback speed')
			: tr('Fades for this song', 'この曲のフェード')}
		backLabel={uiText('Back')}
		onclose={() => (settings = null)}
	>
		{#if settings === 'speed'}<SoundSettings speedOnly {rotary} />
		{:else if session.userId}{#key JSON.stringify( [session.serverUrl, session.userId, track.id] )}<SongTransitionSettings
					serverUrl={session.serverUrl}
					userId={session.userId}
					trackId={track.id}
				/>{/key}{/if}
	</PlayerSheet>
{/if}

<style>
	.actions-menu {
		--row-padding: 0.75rem;
		--row-gap: 0.85rem;
	}
	header {
		display: grid;
		gap: 0.2rem;
		padding: 0.25rem var(--row-padding) 0.8rem;
		overflow-wrap: anywhere;
	}
	header strong {
		font-size: 1.12rem;
	}
	header span,
	h3 {
		color: var(--muted);
	}
	details,
	section {
		border-block-start: 1px solid var(--line);
	}
	summary {
		list-style: none;
		display: flex;
		align-items: center;
		gap: var(--row-gap);
		min-height: 48px;
		padding-inline: var(--row-padding);
		cursor: pointer;
		font-weight: 650;
	}
	summary::-webkit-details-marker {
		display: none;
	}
	summary :global(svg),
	.rows > :global(button > svg),
	.screen-on > :global(svg) {
		width: 20px;
		height: 20px;
		flex: none;
	}
	summary :global(.disclosure) {
		margin-inline-start: auto;
		width: 16px;
	}
	details[open] > summary :global(.disclosure) {
		transform: rotate(180deg);
	}
	h3 {
		margin: 0.75rem var(--row-padding) 0.2rem;
		font-size: 0.86rem;
	}
	.rows {
		display: grid;
		min-width: 0;
		padding-block: 0.15rem 0.4rem;
	}
	.actions-menu .rows > :global(button),
	.actions-menu .rows :global(.action-list > button) {
		display: flex;
		align-items: center;
		justify-content: flex-start;
		gap: var(--row-gap);
		width: 100%;
		max-width: 100%;
		min-height: 46px;
		height: auto;
		padding: 0.45rem var(--row-padding);
		border: 0;
		border-radius: var(--radius);
		background: transparent;
		box-shadow: none;
		backdrop-filter: none;
		color: var(--text);
		font: inherit;
		text-align: start;
	}
	.rows > :global(button:active),
	.rows :global(.action-list > button:active) {
		background: var(--surface);
	}
	.rows > :global(button[aria-pressed='true']),
	.rows :global(.action-list > button[aria-pressed='true']) {
		color: var(--accent);
	}
	.rows :global(button > .face.labeled) {
		flex-direction: row;
		gap: var(--row-gap);
	}
	.rows :global(.face.labeled .glyph) {
		width: 20px;
		flex: none;
	}
	.rows :global(.face.labeled .caption) {
		font: inherit;
		color: inherit;
	}
	.screen-on {
		display: flex;
		align-items: center;
		gap: var(--row-gap);
		min-height: 46px;
		padding: 0.45rem var(--row-padding);
		cursor: pointer;
	}
	.screen-on span {
		flex: 1;
	}
	.rows > :global(.stars) {
		padding-inline: var(--row-padding);
		gap: 0;
	}
</style>
