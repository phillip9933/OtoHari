<script lang="ts">
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { tr, uiText } from '../i18n';
	import {
		deckFinishes,
		deckHaptics,
		playerLook,
		playerLooks,
		setPlayerLook,
		type PlayerLook
	} from './playerLook';

	let error = $state(false);
	function update(changes: Partial<PlayerLook>) {
		error = false;
		try {
			setPlayerLook(changes);
		} catch {
			error = true;
		}
	}
</script>

{#snippet choice<K extends 'style' | 'finish' | 'haptics'>(
	key: K,
	label: string,
	items: Record<PlayerLook[K], readonly [string, string]>
)}
	<label>
		{label}
		<InlineChoice selected={$playerLook[key]} {label}>
			<select
				value={$playerLook[key]}
				onchange={(event) => update({ [key]: event.currentTarget.value })}
			>
				{#each Object.entries<readonly [string, string]>(items) as [id, [en, ja]] (id)}
					<option value={id}>{tr(en, ja)}</option>
				{/each}
			</select>
		</InlineChoice>
	</label>
{/snippet}

<h2 id="theme-now-playing">{uiText('Now Playing style')}</h2>
<div class="settings-panel player-look" data-surface="panel">
	{@render choice('style', tr('Player design', '再生画面のデザイン'), playerLooks)}
	{#if $playerLook.style !== 'classic'}
		{@render choice('finish', tr('Faceplate', 'フェイスプレート'), deckFinishes)}
		{@render choice('haptics', tr('Haptic feedback', '触覚フィードバック'), deckHaptics)}
		<p>
			{tr(
				'Decks use a fixed arrangement. Switch to Classic to use your custom layout.',
				'デッキは固定レイアウトです。カスタムレイアウトを使うには「クラシック」に切り替えてください。'
			)}
		</p>
	{:else}
		<label class="dial-setting">
			<span>{tr('Rotary controls', 'ロータリー操作')}</span>
			<input
				type="checkbox"
				checked={$playerLook.dials}
				onchange={(event) => update({ dials: event.currentTarget.checked })}
			/>
		</label>
	{/if}
	{#if error}<p role="alert">
			{tr('Could not save the player style.', '再生画面のスタイルを保存できませんでした。')}
		</p>{/if}
</div>

<style>
	.player-look,
	label:not(.dial-setting) {
		display: grid;
		gap: 0.55rem;
	}
	.player-look {
		gap: 0.9rem;
	}
	.dial-setting {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 1rem;
	}
	p {
		margin: 0;
	}
</style>
