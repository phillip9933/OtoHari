<script lang="ts">
	import { onMount } from 'svelte';
	import { tr, uiText } from '../i18n';
	import type { PlayerLayoutTarget, Section } from '../boards/layout';
	import PlayerStyleTransfer from './PlayerStyleTransfer.svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { defaultGridLayout } from './grid';
	import { exportPlayerStyle, importPlayerStyle } from './playerStyle';

	let {
		scope,
		target,
		sections,
		onload
	}: {
		scope: string;
		target: PlayerLayoutTarget;
		sections: Section[];
		onload: (items: Section[]) => void;
	} = $props();
	const prefix = $derived('otohari.player.presets.v1.' + scope + '.');
	const tabs = [
		['presets', 'Presets'],
		['share', 'Share with QR code'],
		['export', 'Export'],
		['import', 'Import']
	] as const;
	let tab = $state<(typeof tabs)[number][0]>('presets');
	let exportName = $state('');
	let shareName = $state('');
	let names = $state<string[]>([]);
	let name = $state('');
	let selected = $state('classic');
	let status = $state('');
	function refresh() {
		names = Object.keys(localStorage)
			.filter((key) => key.startsWith(prefix))
			.map((key) => key.slice(prefix.length))
			.sort((a, b) => a.localeCompare(b));
	}
	onMount(() => {
		try {
			refresh();
		} catch {
			status = uiText('Could not read saved layouts.');
		}
	});
	function save() {
		const title = name.trim();
		if (!title) return;
		try {
			if (localStorage.getItem(prefix + title) !== null) {
				status = tr(
					'A layout already has that name. Choose another name.',
					'その名前は使用中です。別の名前を入力してください。'
				);
				return;
			}
			localStorage.setItem(prefix + title, exportPlayerStyle(sections));
			refresh();
			selected = 'saved:' + title;
			name = '';
			status = tr('Layout saved on this device.', 'この端末にレイアウトを保存しました。');
		} catch {
			status = tr(
				'Could not save this layout on the device.',
				'この端末にレイアウトを保存できませんでした。'
			);
		}
	}
	function load() {
		try {
			if (selected.startsWith('saved:')) {
				const value = localStorage.getItem(prefix + selected.slice(6));
				if (!value) throw new Error();
				onload(importPlayerStyle(value));
			} else {
				const tiles = defaultGridLayout(target);
				if (selected === 'turntable' || selected === 'cassette') {
					const deck = selected;
					const art = tiles.find((s) => s.id === 'player-artwork')!;
					art.artworkStyle = deck;
					art.artworkFinish = art.playerFinish = deck === 'turntable' ? 'walnut' : 'graphite';
					art.artworkBehind = true;
					for (const tile of tiles) {
						if (
							[
								'player-toggle',
								'player-previous',
								'player-next',
								'player-shuffle',
								'player-repeat'
							].includes(tile.id)
						) {
							tile.buttonStyle = deck === 'turntable' ? 'round' : 'deck';
							tile.buttonFinish = deck === 'turntable' ? 'silver' : 'piano-black';
						}
						if (tile.id === 'player-timeline') {
							tile.seekStyle = 'fader';
							tile.faderOpacity = 0;
						}
					}
					const { x, y, w, h } = art.grid;
					tiles.push({
						id: 'player-volume',
						title: '',
						preview: true,
						rotary: true,
						grid: { x: x + w - 4, y: y + h - 4, w: 4, h: 4 }
					});
				}
				onload(tiles);
			}
		} catch {
			status = tr('Could not load this preset.', 'このプリセットを読み込めませんでした。');
		}
	}
	function manage(remove: boolean) {
		if (!selected.startsWith('saved:')) return;
		const key = prefix + selected.slice(6);
		try {
			if (remove) {
				localStorage.removeItem(key);
				selected = 'classic';
				refresh();
				status = tr('Saved preset removed.', '保存したプリセットを削除しました。');
			} else {
				localStorage.setItem(key, exportPlayerStyle(sections));
				status = tr('Saved preset updated.', '保存したプリセットを更新しました。');
			}
		} catch {
			status = tr('Could not change this preset.', 'プリセットを変更できませんでした。');
		}
	}
</script>

<div class="library">
	<div
		class="settings-tabs"
		role="group"
		aria-label={tr('Layout library actions', 'ライブラリ操作')}
	>
		{#each tabs as [id, label] (id)}
			<button
				aria-pressed={tab === id}
				onclick={() => {
					if (id === 'share' && tab === 'presets') {
						shareName = selected.startsWith('saved:') ? selected.slice(6) : '';
					}
					tab = id;
					status = '';
				}}>{uiText(label)}</button
			>
		{/each}
	</div>
	{#if tab === 'presets'}
		<p>
			{tr(
				'Load a preset to edit it. Apply layout makes your edits active on this screen.',
				'プリセットを読み込んで編集できます。「レイアウトを適用」でこの画面に反映します。'
			)}
		</p>
		<label
			>{uiText('Preset')}
			<InlineChoice {selected} label={uiText('Preset')}>
				<select bind:value={selected} onchange={() => (status = '')}>
					<optgroup label={tr('Built in', '標準')}>
						<option value="classic">{tr('Classic (default)', 'クラシック（標準）')}</option>
						<option value="cassette">{tr('Cassette player', 'カセットプレーヤー')}</option>
						<option value="turntable">{tr('Record player', 'レコードプレーヤー')}</option>
					</optgroup>
					{#if names.length}<optgroup label={tr('My layouts', 'マイレイアウト')}>
							{#each names as title (title)}<option value={'saved:' + title}>{title}</option>{/each}
						</optgroup>{/if}
				</select>
			</InlineChoice>
		</label>
		<div class="settings-actions">
			<button class="secondary" onclick={load}
				>{tr('Load into editor', 'エディターに読み込む')}</button
			>
			{#if selected.startsWith('saved:')}
				<button class="secondary" onclick={() => manage(false)}
					>{tr('Replace with current edits', '編集中の内容で上書き')}</button
				>
				<button class="secondary" onclick={() => manage(true)}
					>{tr('Remove saved preset', 'プリセットを削除')}</button
				>
			{/if}
		</div>
		<label
			>{tr('New preset name', '新しいプリセット名')}<input
				maxlength="64"
				bind:value={name}
			/></label
		>
		<button class="secondary" disabled={!name.trim()} onclick={save}
			>{tr('Save a copy', 'コピーを保存')}</button
		>
		{#if status}<p role="status">{status}</p>{/if}
	{:else}
		{@const sourceName = tab === 'share' ? shareName : exportName}
		{#if tab !== 'import'}
			<label
				>{tab === 'share' ? uiText('Layout to share') : tr('Layout to export', 'エクスポートするレイアウト')}
				<InlineChoice selected={sourceName}>
					<select value={sourceName} onchange={(event) => {
						if (tab === 'share') shareName = event.currentTarget.value;
						else exportName = event.currentTarget.value;
					}}>
						<option value="">{tr('Current edits', '編集中の内容')}</option>
						<optgroup label={tr('Saved layouts', '保存したレイアウト')}>
							{#each names as title (title)}<option value={title}>{title}</option>{/each}
						</optgroup>
					</select>
				</InlineChoice>
			</label>
		{/if}
		{#key tab + ':' + sourceName}
			<PlayerStyleTransfer
				{sections}
				mode={tab}
				savedKey={sourceName ? prefix + sourceName : undefined}
				{onload}
			/>
		{/key}
	{/if}
</div>

<style>
	.library {
		padding: 0.35rem 0 0.65rem;
	}
	.library p {
		color: var(--muted);
	}
	.library .settings-tabs {
		display: grid;
		grid-template-columns: repeat(2, minmax(0, 1fr));
	}
	.library .settings-actions {
		display: flex;
		flex-wrap: wrap;
		gap: 0.4rem;
		margin-bottom: 1rem;
	}

	label {
		display: grid;
		gap: 0.35rem;
		margin-block: 0.6rem;
	}
</style>
