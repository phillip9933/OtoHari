<script lang="ts">
	import { uiText, tr } from '../i18n';
	import { CassetteTape, Disc3, DiscAlbum, Image, Play } from '@lucide/svelte';
	import { buttonFeedback, supportsButtonStyle } from './buttonStyle';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import type { Section } from '../boards/layout';
	import { gridIconSize } from './grid';
	import { defaultFieldLabel, supportsPlayerLines, isPlayerMetadata } from './layout';
	let { field, change }: { field: Section; change: (patch: Partial<Section>) => void } = $props();
	const horizontal = $derived(field.align ?? (isPlayerMetadata(field.id) ? 'start' : 'center'));
	const labelShown = $derived(!!field.title || (field.showLabel ?? defaultFieldLabel(field)));
	const labelName = $derived(field.labelName?.trim() || field.title);
	const hasIcon = $derived(supportsButtonStyle(field.id));
	const feedback = $derived(hasIcon ? buttonFeedback(field) : (field.buttonHaptics ?? 'soft'));
	const artwork = [
		['cover', 'Album cover', Image],
		['cassette', 'Cassette deck', CassetteTape],
		['record', 'Record deck', DiscAlbum],
		['turntable', 'Turntable', Disc3]
	] as const;
	const keys = [
		['outline', 'Outline'],
		['deck', 'Deck key'],
		['round', 'Round key'],
		['rocker', tr('Rectangular key', '長方形キー')],
		['square', tr('Square key · sharp corners', '角型の正方形キー')],
		['bar', tr('Rectangular key · sharp corners', '角型の長方形キー')]
	] as const;
	const hasButtonFace = $derived(!!field.buttonStyle && field.buttonStyle !== 'outline');
	function number(input: HTMLInputElement, min: number, max: number) {
		return Number.isFinite(input.valueAsNumber)
			? Math.max(min, Math.min(max, input.valueAsNumber))
			: undefined;
	}
</script>

{#snippet haptics()}
	<div class="styles">
		<label
			>{uiText('Haptic feedback')}
			<InlineChoice label={uiText('Haptic feedback')} selected={feedback}>
				<select
					value={feedback}
					onchange={(e) =>
						change({ buttonHaptics: e.currentTarget.value as Section['buttonHaptics'] })}
				>
					<option value="off">{uiText('Off')}</option><option value="soft">{uiText('Soft')}</option
					><option value="firm">{uiText('Firm')}</option>
				</select>
			</InlineChoice>
		</label>
	</div>
{/snippet}

{#if field.id === 'player-artwork'}
	<details>
		<summary>{tr('Player surface', 'プレーヤーの外観')}</summary>
		<div class="styles">
			<label>
				{tr('Player finish', 'プレーヤーの仕上げ')}
				<InlineChoice selected={field.playerFinish ?? 'theme'}>
					<select value={field.playerFinish ?? 'theme'}
						onchange={(e) => change({ playerFinish: e.currentTarget.value as Section['playerFinish'] })}>
						<option value="theme">{uiText('Theme')}</option>
						<option value="graphite">{tr('Graphite', 'グラファイト')}</option>
						<option value="silver">{tr('Brushed silver', 'ヘアラインシルバー')}</option>
						<option value="walnut">{tr('Walnut', 'ウォールナット')}</option>
					</select>
				</InlineChoice>
			</label>
			<label class="check">
				<input type="checkbox" checked={field.artworkBehind ?? false}
					onchange={(e) => {
						const input = e.currentTarget;
						change({ artworkBehind: input.checked });
						input.checked = field.artworkBehind ?? false;
					}} />
				{tr('Artwork behind controls', '操作の背面にアートワークを表示')}
			</label>
		</div>
	</details>
	<details>
		<summary
			>{uiText('Artwork style')}<small
				>{uiText(artwork.find(([id]) => id === field.artworkStyle)?.[1] ?? 'Album cover')}</small
			></summary
		>
		<div class="variants" role="group" aria-label={uiText('Artwork style')}>
			{#each artwork as [id, label, Icon] (id)}
				<button
					aria-pressed={(field.artworkStyle ?? 'cover') === id}
					onclick={() => change({ artworkStyle: id })}><Icon size={22} />{uiText(label)}</button
				>
			{/each}
		</div>
		{#if field.artworkStyle && field.artworkStyle !== 'cover'}
			<div class="styles">
				<label
					>{uiText('Finish')}
					<InlineChoice label={uiText('Finish')} selected={field.artworkFinish ?? 'graphite'}>
						<select
							value={field.artworkFinish ?? 'graphite'}
							onchange={(e) =>
								change({ artworkFinish: e.currentTarget.value as Section['artworkFinish'] })}
						>
							<option value="graphite">{uiText('Graphite')}</option><option value="silver"
								>{uiText('Silver')}</option
							>
						</select>
					</InlineChoice>
				</label>
			</div>
			{#if field.artworkStyle === 'turntable'}
				<div class="styles">
					<label>{tr('Record artwork', 'レコードのアートワーク')}
						<InlineChoice label={tr('Record artwork', 'レコードのアートワーク')} selected={field.recordCoverage ?? 'label'}>
							<select value={field.recordCoverage ?? 'label'} onchange={(e) => change({ recordCoverage: e.currentTarget.value as Section['recordCoverage'] })}>
								<option value="label">{tr('Center label', '中央のラベル')}</option>
								<option value="full">{tr('Full record', 'レコード全面')}</option>
							</select>
						</InlineChoice>
					</label>
					<label class="check"><input type="checkbox" checked={field.spinArtwork ?? true}
						onchange={(e) => change({ spinArtwork: e.currentTarget.checked })} />
						{tr('Spin artwork with record', 'レコードと一緒に回転')}
					</label>
				</div>
			{/if}
			{@render haptics()}
		{/if}
	</details>
{/if}
{#if hasIcon}
	<details>
		<summary
			>{uiText('Button style')}<small
				>{uiText(keys.find(([id]) => id === field.buttonStyle)?.[1] ?? 'Outline')}</small
			></summary
		>
		<div class="variants" role="group" aria-label={uiText('Button style')}>
			{#each keys as [id, label] (id)}
				<button
					aria-pressed={(field.buttonStyle ?? 'outline') === id}
					onclick={() => change({ buttonStyle: id })}
				>
					<span class="key-sample" data-key={id}><Play size={14} /></span>{uiText(label)}
				</button>
			{/each}
		</div>
		{#if hasButtonFace}
			<div class="styles">
				<label>
					{tr('Button finish', 'ボタンの仕上げ')}
					<InlineChoice selected={field.buttonFinish ?? ''}>
						<select value={field.buttonFinish ?? ''} onchange={(e) =>
							change({ buttonFinish: (e.currentTarget.value || undefined) as Section['buttonFinish'] })}>
							<option value="">{tr('Original', 'オリジナル')}</option>
							<option value="silver">{tr('Brushed silver', 'ヘアラインシルバー')}</option>
							<option value="graphite">{tr('Graphite', 'グラファイト')}</option>
							<option value="bronze">{tr('Bronze', 'ブロンズ')}</option>
							<option value="gold">{tr('Gold', 'ゴールド')}</option>
							<option value="piano-black">{tr('Piano black', 'ピアノブラック')}</option>
							<option value="black">{tr('Black', 'ブラック')}</option>
						</select>
					</InlineChoice>
				</label>
			</div>
		{/if}
		{@render haptics()}
	</details>
{/if}
{#if hasIcon}
	<details>
		<summary>{tr('Button colors', 'ボタンの色')}</summary>
		<div class="styles">
			{#each [{ key: 'buttonColor', label: tr('Button face', 'ボタンの表面'), fallback: '#c4cdd1' }, { key: 'buttonIconColor', label: tr('Icon color', 'アイコンの色'), fallback: '#202a30' }] as color (color.key)}
				{@const key = color.key as 'buttonColor' | 'buttonIconColor'}
				{#if key !== 'buttonColor' || hasButtonFace}
					<label>{color.label}<input type="color" value={field[key] ?? color.fallback}
						onchange={(e) => change({ [key]: e.currentTarget.value })} /></label>
					{#if field[key]}<button type="button" onclick={() => change({ [key]: undefined })}>{uiText('Reset')} {color.label.toLocaleLowerCase()}</button>{/if}
				{/if}
			{/each}
		</div>
	</details>
{/if}
{#if hasIcon}
	<details>
		<summary
			>{uiText('Icon size')}<small
				>{field.iconMode === 'fill'
					? tr('Fill tile', 'タイルに合わせる')
					: (field.iconSize ?? gridIconSize(field.id)) + ' px'}</small
			></summary
		>
		<div class="styles">
			<label
				>{tr('Icon sizing', 'アイコンのサイズ指定')}<InlineChoice
					selected={field.iconMode ?? 'fixed'}
				>
					<select
						value={field.iconMode ?? 'fixed'}
						onchange={(e) => change({ iconMode: e.currentTarget.value as Section['iconMode'] })}
					>
						<option value="fixed">{tr('Fixed size', '固定サイズ')}</option>
						<option value="fill">{tr('Fill tile', 'タイルに合わせる')}</option>
					</select></InlineChoice
				></label
			>
			{#if field.iconMode !== 'fill'}
				<label
					>{uiText('Icon size (px)')}<input
						type="number"
						min="12"
						max="64"
						value={field.iconSize ?? gridIconSize(field.id)}
						onchange={(e) => change({ iconSize: number(e.currentTarget, 12, 64) })}
					/></label
				>
			{/if}
		</div>
	</details>
{/if}
<details>
	<summary
		>{uiText('Spacing and alignment')}<small
			>{field.padding ?? 0} px · {uiText(
				horizontal === 'center' ? 'Center' : horizontal === 'end' ? 'End' : 'Start'
			)}</small
		></summary
	>
	<div class="styles">
		<label
			>{uiText('Horizontal alignment')}<InlineChoice selected={horizontal}
				><select
					value={horizontal}
					onchange={(e) =>
						change({ align: (e.currentTarget.value || undefined) as Section['align'] })}
				>
					<option value="start">{uiText('Start')}</option><option value="center"
						>{uiText('Center')}</option
					><option value="end">{uiText('End')}</option></select
				></InlineChoice
			></label
		>

		<label
			>{uiText('Padding (px)')}<input
				aria-label={uiText('Padding')}
				type="number"
				inputmode="decimal"
				step="any"
				min="0"
				max="32"
				value={field.padding ?? 0}
				onchange={(e) => change({ padding: number(e.currentTarget, 0, 32) })}
			/></label
		>
		<label
			>{uiText('Vertical alignment')}<InlineChoice selected={field.vAlign ?? 'center'}
				><select
					value={field.vAlign ?? 'center'}
					onchange={(e) =>
						change({ vAlign: (e.currentTarget.value || undefined) as Section['vAlign'] })}
				>
					<option value="start">{uiText('Top')}</option><option value="center"
						>{uiText('Center')}</option
					><option value="end">{uiText('Bottom')}</option></select
				></InlineChoice
			></label
		>
	</div>
</details>
<details>
	<summary>{uiText('Label')}<small>{uiText(labelShown ? 'Show' : 'Hidden')}</small></summary>
	<div class="styles">
		<label
			>{uiText('Label')}<InlineChoice
				selected={labelShown ? 'show' : 'hidden'}
				label={uiText('Label')}
				><select
					value={labelShown ? 'show' : 'hidden'}
					onchange={(e) =>
						change({ showLabel: e.currentTarget.value === 'show', labelName, title: '' })}
					><option value="hidden">{uiText('Hidden')}</option><option value="show"
						>{uiText('Show')}</option
					></select
				></InlineChoice
			></label
		>
		{#if labelShown}
			<label
				>{uiText('Label name')}<input
					maxlength="64"
					value={field.labelName ?? field.title}
					placeholder={uiText('Field name')}
					oninput={(e) => change({ labelName: e.currentTarget.value, showLabel: true, title: '' })}
				/></label
			>
			<label
				>{uiText('Label position')}<InlineChoice selected={field.labelPosition ?? 'below'}
					><select
						value={field.labelPosition ?? 'below'}
						onchange={(e) =>
							change({
								labelPosition: e.currentTarget.value as Section['labelPosition'],
								labelName,
								showLabel: true,
								title: ''
							})}
						><option value="above">{uiText('Above')}</option><option value="below"
							>{uiText('Below')}</option
						></select
					></InlineChoice
				></label
			>
		{/if}
	</div>
</details>
{#if field.id === 'player-seek' || field.id === 'player-timeline'}
	<details>
		<summary>{uiText('Playback position')}</summary>
		<div class="styles">
			<label class="check"
				><input
					type="checkbox"
					checked={!!field.rotary}
					onchange={(e) => change({ rotary: e.currentTarget.checked })}
				/>{uiText('Rotary seek control')}</label
			>
			<label
				>{uiText('Seek bar style')}<InlineChoice selected={field.seekStyle ?? 'standard'}
					><select
						value={field.seekStyle ?? 'standard'}
						onchange={(e) => change({ seekStyle: e.currentTarget.value as Section['seekStyle'] })}
						><option value="standard">{uiText('Standard')}</option><option value="animated"
							>{uiText('Animated')}</option
						><option value="waveform">{uiText('Waveform')}</option>
						<option value="fader">{tr('Fader', 'フェーダー')}</option></select
					></InlineChoice
				></label
			>
			{#if field.seekStyle === 'fader'}
				<label>
					<span>{tr('Fader background opacity', 'フェーダー背景の不透明度')} · {field.faderOpacity ?? 100}%</span>
					<input
						aria-label={tr('Fader background opacity', 'フェーダー背景の不透明度')}
						type="range"
						min="0"
						max="100"
						value={field.faderOpacity ?? 100}
						onchange={(e) => change({ faderOpacity: e.currentTarget.valueAsNumber })}
					/>
				</label>
			{/if}
			{#each [['showElapsed', 'Elapsed time'], ['showDuration', 'Total time'], ['showRemaining', 'Remaining time']] as [key, label] (key)}
				{@const property = key as 'showElapsed' | 'showDuration' | 'showRemaining'}<label
					class="check"
					><input
						type="checkbox"
						checked={field[property] ?? property !== 'showRemaining'}
						onchange={(e) => change({ [property]: e.currentTarget.checked })}
					/>{uiText(label)}</label
				>{/each}
		</div>
		{#if field.rotary}{@render haptics()}{/if}
	</details>
{/if}
{#if field.id === 'player-volume'}
	<details>
		<summary>{tr('Volume control', '音量調整')}</summary>
		<div class="styles">
			<label class="check"><input type="checkbox" checked={field.rotary ?? false}
				onchange={(e) => change({ rotary: e.currentTarget.checked })} />
				{tr('Rotary knob', '回転ノブ')}
			</label>
		</div>
	</details>
{/if}
{#if field.id === 'player-lyrics'}<details>
		<summary>{uiText('Lyrics display')}</summary>
		<div class="styles">
			<label
				>{uiText('Lyrics display')}<InlineChoice selected={field.lyricsMode ?? 'artwork'}
					><select
						value={field.lyricsMode ?? 'artwork'}
						onchange={(e) => change({ lyricsMode: e.currentTarget.value as Section['lyricsMode'] })}
						><option value="artwork">{uiText('Over artwork')}</option><option value="sheet"
							>{uiText('Bottom sheet')}</option
						></select
					></InlineChoice
				></label
			>
		</div>
	</details>{/if}
{#if supportsPlayerLines(field.id)}
	<details>
		<summary>{uiText('Text formatting')}</summary>
		<div class="styles">
			<label
				>{uiText('Text size')}<InlineChoice selected={field.textSize ?? 'normal'}
					><select
						value={field.textSize ?? 'normal'}
						onchange={(e) => change({ textSize: e.currentTarget.value as Section['textSize'] })}
					>
						<option value="small">{uiText('Small')}</option><option value="normal"
							>{uiText('Normal')}</option
						><option value="large">{uiText('Large')}</option></select
					></InlineChoice
				></label
			>

			<label
				>{uiText('Maximum lines')}<InlineChoice selected={String(field.maxLines ?? 0)}
					><select
						value={String(field.maxLines ?? 0)}
						onchange={(e) =>
							change({
								maxLines: Number(e.currentTarget.value)
							})}
					>
						<option value="0">{uiText('Unlimited')}</option
						>{#each Array.from({ length: 8 }, (_, i) => i + 1) as n (n)}<option value={String(n)}
								>{n}</option
							>{/each}</select
					></InlineChoice
				></label
			>
			<label class="check"
				><input
					type="checkbox"
					checked={!!field.reserveLines}
					disabled={!field.maxLines}
					onchange={(e) => change({ reserveLines: e.currentTarget.checked })}
				/>{uiText('Reserve all lines')}</label
			>
		</div>
	</details>
{/if}

<style>
	details {
		border-top: 1px solid var(--line);
	}
	summary {
		min-height: 2.8rem;
		align-content: center;
		cursor: pointer;
	}
	summary small {
		color: var(--muted);
		float: inline-end;
	}
	details[open] {
		padding-bottom: 0.65rem;
	}
	.variants {
		display: grid;
		gap: 0.4rem;
		grid-template-columns: repeat(auto-fit, minmax(min(100%, 5rem), 1fr));
	}
	.variants button {
		display: flex;
		flex-direction: column;
		justify-content: center;
		align-items: center;
		gap: 0.3rem;
		min-height: 3.8rem;
		padding: 0.35rem;
		font-size: 0.85rem;
	}
	.variants button[aria-pressed='true'] {
		border-color: var(--accent);
		color: var(--accent);
	}
	.variants + .styles {
		margin-top: 0.5rem;
	}
	.key-sample {
		display: grid;
		place-items: center;
		color: inherit;
		width: 1.7rem;
		height: 1.45rem;
	}
	.key-sample[data-key='square'],
	.key-sample[data-key='bar'],
	.key-sample[data-key='deck'],
	.key-sample[data-key='round'],
	.key-sample[data-key='rocker'] {
		border: 1px solid var(--line);
		border-radius: 0.27rem;
		background: linear-gradient(var(--surface), var(--bg));
		box-shadow:
			inset 0 1px #fff3,
			0 2px #0007;
	}
	.key-sample[data-key='round'] {
		width: 1.45rem;
		border-radius: 50%;
	}
	.key-sample[data-key='bar'],
	.key-sample[data-key='rocker'] {
		width: 2rem;
		height: 1.2rem;
		border-radius: 0.18rem;
	}

	.key-sample:is([data-key=bar], [data-key=square]) { border-radius: 1px; }

	.styles {
		display: grid;
		grid-template-columns: repeat(auto-fit, minmax(min(100%, 8.5rem), 1fr));
		gap: 0.45rem;
	}
	.styles label {
		min-width: 0;
		display: grid;
		gap: 0.18rem;
	}
	.styles select,
	.styles input {
		width: 100%;
		min-width: 0;
	}
	.styles .check {
		display: flex;
		gap: 0.4rem;
		align-items: center;
		align-self: end;
		min-height: 44px;
	}
	.styles .check input {
		width: 1.15rem;
		flex: none;
	}
</style>
