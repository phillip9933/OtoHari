<script lang="ts">
	import { tr, uiText } from '../i18n';
	import { errorMessage } from '../catalog/catalog';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { fadeLengths } from './streaming';
	import { nativeFades, type SongTransition } from './native';

	let { serverUrl, userId, trackId }: { serverUrl: string; userId: string; trackId: string } =
		$props();
	let rule = $state<SongTransition>(),
		busy = $state(false),
		message = $state('');
	const edges = [
		{ key: 'fadeInMs', label: 'Fade in' },
		{ key: 'fadeOutMs', label: 'Fade out' }
	] as const;

	async function request(change?: SongTransition) {
		if (busy) return;
		busy = true;
		message = '';
		try {
			rule = await nativeFades.songTransition({ serverUrl, userId, trackId, ...change });
		} catch (error) {
			message = errorMessage(error);
		} finally {
			busy = false;
		}
	}
</script>

<details
	class="song-transition"
	ontoggle={(event) => {
		if (event.currentTarget.open && !rule) void request();
	}}
>
	<summary>{tr('Fades for this song', 'この曲のフェード')}</summary>
	{#if rule}
		<label
			>{tr('Transition', 'トランジション')}
			<InlineChoice selected={rule.mode} label={tr('Transition', 'トランジション')}>
				<select
					value={rule.mode}
					disabled={busy}
					onchange={(e) =>
						rule && request({ ...rule, mode: e.currentTarget.value as SongTransition['mode'] })}
				>
					<option value="inherit">{tr('Use playback settings', '再生設定を使用')}</option>
					<option value="off">{tr('No fades', 'フェードなし')}</option>
					<option value="custom">{tr('Choose fade times', 'フェード時間を指定')}</option>
				</select>
			</InlineChoice>
		</label>
		{#if rule.mode === 'custom'}
			{#each edges as edge (edge.key)}
				<label
					>{uiText(edge.label)}
					<InlineChoice selected={rule[edge.key]} label={uiText(edge.label)}>
						<select
							value={rule[edge.key]}
							disabled={busy}
							onchange={(e) =>
								rule && request({ ...rule, [edge.key]: Number(e.currentTarget.value) })}
						>
							{#each fadeLengths as ms (ms)}<option value={ms}
									>{ms ? tr(ms / 1000 + ' seconds', ms / 1000 + ' 秒') : uiText('Off')}</option
								>{/each}
						</select>
					</InlineChoice>
				</label>
			{/each}
		{/if}
	{/if}
	{#if message}<p role="alert">{message}</p>{/if}
</details>

<style>
	.song-transition {
		padding: 0.5rem 0;
	}
	summary {
		cursor: pointer;
	}
	label {
		display: grid;
		gap: 0.25rem;
		margin-block-start: 0.65rem;
	}
</style>
