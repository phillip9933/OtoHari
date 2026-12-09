<script lang="ts">
	import { EllipsisVertical, Play, RefreshCw, Shuffle } from '@lucide/svelte';
	import type { Snippet } from 'svelte';
	import { tr, uiText } from '../i18n';
	import PlayerSheet from '../player/PlayerSheet.svelte';

	let {
		title,
		playLabel = 'Play playlist',
		shuffleLabel = 'Shuffle playlist',
		disabled,
		refreshing = false,
		onplay,
		onshuffle,
		onrefresh,
		more
	}: {
		title: string;
		playLabel?: string;
		shuffleLabel?: string;
		disabled: boolean;
		refreshing?: boolean;
		onplay: () => void;
		onshuffle: () => void;
		onrefresh?: () => void;
		more: Snippet<[() => void]>;
	} = $props();
	let open = $state(false);
	function close() {
		open = false;
	}
	const refreshLabel = $derived(tr('Refresh smart playlist', 'スマートプレイリストを更新'));
</script>

<div class="controls" role="group" aria-label={tr('Playlist controls', 'プレイリスト操作')}>
	<button class="primary playback" {disabled} aria-label={uiText(playLabel)} onclick={onplay}>
		<Play size={17} aria-hidden="true" /><span>{uiText('Play')}</span>
	</button>
	<button class="secondary playback" {disabled} aria-label={uiText(shuffleLabel)} onclick={onshuffle}>
		<Shuffle size={17} aria-hidden="true" /><span>{uiText('Shuffle')}</span>
	</button>
	{#if onrefresh}
		<button
			class="icon-button"
			aria-label={refreshLabel}
			title={refreshLabel}
			aria-busy={refreshing}
			disabled={refreshing}
			onclick={onrefresh}
		><RefreshCw size={18} aria-hidden="true" /></button>
	{/if}
	<button
		class="icon-button more"
		aria-label={tr('More playlist actions', 'プレイリストのその他の操作')}
		aria-haspopup="dialog"
		aria-expanded={open}
		onclick={() => (open = true)}
	><EllipsisVertical size={20} aria-hidden="true" /></button>
</div>
{#if open}
	<PlayerSheet title={tr('Playlist actions', 'プレイリスト操作')} context={title} onclose={close}>
		<div class="menu">{@render more(close)}</div>
	</PlayerSheet>
{/if}

<style>
	.controls {
		display: flex;
		align-items: center;
		gap: 0.5rem;
		margin-block: 0.7rem 0.8rem;
		min-width: 0;
	}
	.controls .playback {
		flex-wrap: nowrap;
		min-width: 44px;
		padding-inline: 0.65rem;
		text-align: center;
	}
	.playback span {
		min-width: 0;
		overflow-wrap: anywhere;
	}
	.controls .icon-button {
		flex: 0 0 44px;
	}
	.more {
		margin-inline-start: auto;
	}
	.menu > :global(:is(button, a)) {
		display: flex;
		align-items: center;
		justify-content: flex-start;
		gap: 0.65rem;
		width: 100%;
		min-height: 44px;
		margin: 0;
		padding: 0.55rem 0.3rem;
		text-align: start;
		overflow-wrap: anywhere;
		color: var(--text);
		border-bottom: 1px solid var(--line);
	}
</style>
