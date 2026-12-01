<script lang="ts">
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { tr } from '../i18n';
	import {
		controlFinishes,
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

<h2 id="theme-now-playing">{tr('Now Playing style', '再生画面のスタイル')}</h2>
<div class="settings-panel player-look" data-surface="panel">
	<label>
		{tr('Artwork style', 'アートワークのスタイル')}
		<InlineChoice
			selected={$playerLook.style}
			label={tr('Artwork style', 'アートワークのスタイル')}
		>
			<select
				value={$playerLook.style}
				onchange={(event) => update({ style: event.currentTarget.value as PlayerLook['style'] })}
			>
				{#each Object.entries(playerLooks) as [id, [en, ja]] (id)}
					<option value={id}>{tr(en, ja)}</option>
				{/each}
			</select>
		</InlineChoice>
	</label>
	<label>
		{tr('Transport buttons', '再生操作ボタン')}
		<InlineChoice selected={$playerLook.finish} label={tr('Transport buttons', '再生操作ボタン')}>
			<select
				value={$playerLook.finish}
				onchange={(event) => update({ finish: event.currentTarget.value as PlayerLook['finish'] })}
			>
				{#each Object.entries(controlFinishes) as [id, [en, ja]] (id)}
					<option value={id}>{tr(en, ja)}</option>
				{/each}
			</select>
		</InlineChoice>
	</label>
	<label class="dial-setting">
		<span>{tr('Rotary controls', 'ロータリー操作')}</span>
		<input
			type="checkbox"
			checked={$playerLook.dials}
			onchange={(event) => update({ dials: event.currentTarget.checked })}
		/>
	</label>
	<p>
		{tr(
			'Turn the dial beside the playback bar to seek, or open More actions to adjust speed. Saved on this device.',
			'再生バー横のダイヤルで再生位置を調整できます。再生速度は「その他の操作」で変更できます。設定はこの端末に保存されます。'
		)}
	</p>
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
