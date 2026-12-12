<script lang="ts">
	import { uiText, tr } from '../i18n';
	import { CassetteTape, Disc3, DiscAlbum, Image, Play } from '@lucide/svelte';
	import { buttonFeedback, supportsButtonStyle } from './buttonStyle';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import type { Section } from '../boards/layout';
	import { gridIconSize } from './grid';
	import RecordSpeedWheel from './RecordSpeedWheel.svelte';
	import { defaultRecordRpm, defaultFieldLabel, supportsPlayerLines, isPlayerMetadata, mediaFinishes, type MediaFinish } from './layout';
	let { field, change, defaultKey }: { field: Section; defaultKey?: Section['buttonStyle']; change: (patch: Partial<Section>) => void } = $props();
	const horizontal = $derived(field.align ?? (isPlayerMetadata(field.id) ? 'start' : 'center'));
	const labelShown = $derived(!!field.title || (field.showLabel ?? defaultFieldLabel(field)));
	const labelName = $derived(field.labelName?.trim() || field.title);
	const hasIcon = $derived(supportsButtonStyle(field.id));
	const effectiveKey = $derived(field.buttonStyle ?? defaultKey ?? 'outline');
	const feedback = $derived(hasIcon ? buttonFeedback({ ...field, buttonStyle: effectiveKey }) : (field.buttonHaptics ?? 'soft'));
	const artwork = [
		['cover', 'Album cover', Image],
		['cassette', 'Cassette deck', CassetteTape],
		['turntable', 'Turntable', Disc3],
		['cd', tr('CD player', 'CDプレーヤー'), DiscAlbum]
	] as const;
	const finishNames: Record<MediaFinish, string> = {
		theme: tr('Match player surface', 'プレイヤーの背景に合わせる'),
		graphite: uiText('Graphite'),
		silver: uiText('Silver'),
		walnut: tr('Walnut', 'ウォールナット'),
		ivory: tr('Ivory', 'アイボリー'),
		cobalt: tr('Cobalt blue', 'コバルトブルー'),
		berry: tr('Berry', 'ベリー')
	};
	const keys = [
		['outline', 'Outline'],
		['deck', 'Deck key'],
		['round', 'Round key'],
		['piano', tr('Piano key', 'ピアノキー')],
		['lit', tr('Illuminated key', 'イルミネーションキー')],
		['push', tr('Push button', '押しボタン')],
		['keycap', tr('Mechanical key', 'メカニカルキー')],
		['glass', tr('Glass key', 'ガラスキー')],
		['glass-round', tr('Glass button', 'ガラスボタン')],
		['recessed', tr('Recessed button', '埋め込みボタン')],
		['rocker', tr('Rectangular key', '長方形キー')],
		['square', tr('Square key · sharp corners', '角型の正方形キー')],
		['bar', tr('Rectangular key · sharp corners', '角型の長方形キー')]
	] as const;
	const hasButtonFace = $derived(effectiveKey !== 'outline');
	function number(input: HTMLInputElement, min: number, max: number) {
		return Number.isFinite(input.valueAsNumber)
			? Math.max(min, Math.min(max, input.valueAsNumber))
			: undefined;
	}
</script>

{#snippet orientation(key: 'mediaOrientation' | 'buttonOrientation' | 'textOrientation', label: string, automatic = false)}
	<label>{label}
		<InlineChoice {label} selected={field[key] ?? (automatic ? '' : 'horizontal')}>
			<select value={field[key] ?? (automatic ? '' : 'horizontal')}
				onchange={(event) => {
					const value = event.currentTarget.value;
					change({ [key]: value === 'vertical' || value === 'horizontal' ? value : undefined });
				}}>
				{#if automatic}<option value="">{uiText('Auto')}</option>{/if}
				<option value="horizontal">{tr('Horizontal', '横向き')}</option>
				<option value="vertical">{tr('Vertical', '縦向き')}</option>
			</select>
		</InlineChoice>
	</label>
{/snippet}

{#snippet colorPalette(key: 'buttonColor' | 'buttonIconColor' | 'controlFaceColor' | 'controlIndicatorColor', label: string)}
	<fieldset class="palette"><legend>{label}</legend>
		<div class="swatches">
			<button type="button" aria-pressed={!field[key]} onclick={() => change({ [key]: undefined })}>{uiText('Auto')}</button>
			{#each ['#eeeeea', '#bec8cc', '#505c62', '#8f5936', '#cba85f', '#171a1b'] as shade (shade)}
				<button type="button" class="swatch" style:--shade={shade} aria-label={label + ' ' + shade}
					aria-pressed={field[key] === shade} onclick={() => change({ [key]: shade })}></button>
			{/each}
		</div>
		<label>{tr('Hex color', 'カラーコード')}<input type="text" aria-label={label}
			placeholder="#RRGGBB" maxlength="7" value={field[key] ?? ''}
			oninput={(e) => {
				const value = e.currentTarget.value.trim();
				if (!value || /^#[0-9a-f]{6}$/i.test(value)) change({ [key]: value.toLowerCase() || undefined });
			}} onblur={(e) => { e.currentTarget.value = field[key] ?? ''; }} /></label>
	</fieldset>
{/snippet}

{#snippet knobStyle()}
	{#if field.rotary}
		<label>{tr('Knob appearance', 'ノブの外観')}
			<InlineChoice selected={field.knobStyle ?? 'original'}>
				<select value={field.knobStyle ?? 'original'}
					onchange={(e) => change({ knobStyle: e.currentTarget.value === 'listening-room' ? 'listening-room' : undefined })}>
					<option value="original">{tr('Original', 'オリジナル')}</option>
					<option value="listening-room">{tr('DN Listening Room', 'DN リスニングルーム')}</option>
				</select>
			</InlineChoice>
		</label>
	{/if}
{/snippet}

{#snippet controlColors()}
	<div class="styles">
		<label>{tr('Control colors', 'コントロールの色')}
			<InlineChoice selected={field.controlColorMode ?? ''}>
				<select value={field.controlColorMode ?? ''} onchange={(e) => change({ controlColorMode: (e.currentTarget.value || undefined) as Section['controlColorMode'] })}>
					<option value="">{tr('Hardware finish', 'ハードウェア仕上げ')}</option>
					<option value="theme">{tr('Follow theme', 'テーマに合わせる')}</option>
					<option value="custom">{tr('Custom', 'カスタム')}</option>
				</select>
			</InlineChoice>
		</label>
		{#if field.controlColorMode === 'custom'}
			{@render colorPalette('controlFaceColor', field.rotary ? tr('Knob face', 'ノブの表面') : tr('Slider rail', 'スライダーのレール'))}
			{@render colorPalette('controlIndicatorColor', field.rotary ? tr('Knob indicator', 'ノブの目印') : tr('Slider indicator', 'スライダーの目印'))}
		{/if}
	</div>
{/snippet}

{#snippet haptics(label = uiText('Haptic feedback'))}
	<div class="styles">
		<label
			>{label}
			<InlineChoice {label} selected={feedback}>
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
		<summary
			>{uiText('Style')}<small
				>{uiText(artwork.find(([id]) => id === field.artworkStyle)?.[1] ?? 'Album cover')}</small
			></summary
		>
		<div class="variants artwork-styles" role="group" aria-label={uiText('Artwork style')}>
			{#each artwork as [id, label, Icon] (id)}
				<button
					aria-pressed={(field.artworkStyle ?? 'cover') === id}
					onclick={() => change({ artworkStyle: id })}><Icon size={22} /><span>{uiText(label)}</span></button
				>
			{/each}
		</div>
		<div class="styles">
			<label>
				{tr('Background finish', '背景の仕上げ')}
				<InlineChoice selected={field.playerFinish ?? 'theme'}>
					<select value={field.playerFinish ?? 'theme'}
						onchange={(e) => change({ playerFinish: e.currentTarget.value as Section['playerFinish'] })}>
						<option value="theme">{uiText('Theme')}</option>
						<option value="frosted">{uiText('Frosted glass')}</option>
						<option value="graphite">{tr('Graphite', 'グラファイト')}</option>
						<option value="silver">{tr('Brushed silver', 'ヘアラインシルバー')}</option>
						<option value="walnut">{tr('Walnut', 'ウォールナット')}</option>
					</select>
				</InlineChoice>
			</label>
			<label class="check">
				<input type="checkbox" role="switch" checked={field.artworkBehind ?? false}
					onchange={(e) => {
						const input = e.currentTarget;
						change({ artworkBehind: input.checked });
						input.checked = field.artworkBehind ?? false;
					}} />
				{tr('Artwork behind controls', '操作の背面にアートワークを表示')}
			</label>
		</div>
		{#if field.artworkStyle && field.artworkStyle !== 'cover'}
			<div class="styles">
				<label
					>{uiText('Finish')}
					<InlineChoice label={uiText('Finish')} selected={field.artworkFinish ?? 'theme'}>
						<select
							value={field.artworkFinish ?? 'theme'}
							onchange={(e) =>
								change({ artworkFinish: e.currentTarget.value as Section['artworkFinish'] })}
						>
							{#each mediaFinishes as finish (finish)}
								<option value={finish}>{finishNames[finish]}</option>
							{/each}
						</select>
					</InlineChoice>
				</label>
			</div>
			{#if field.artworkStyle !== 'turntable'}
				<div class="styles">
					{#if field.artworkStyle === 'cassette'}
						<label>{tr('Cassette design', 'カセットのデザイン')}
							<InlineChoice selected={field.cassetteDesign ?? 'original'}>
								<select value={field.cassetteDesign ?? 'original'}
									onchange={(event) => change({ cassetteDesign: event.currentTarget.value as Section['cassetteDesign'] })}>
									<option value="original">{tr('Original', 'オリジナル')}</option>
									<option value="portable">{tr('Portable', 'ポータブル')}</option>
									<option value="deck">{tr('Brushed deck', 'ヘアラインデッキ')}</option>
								</select>
							</InlineChoice>
						</label>
						{@render orientation('mediaOrientation', tr('Tape orientation', 'テープの向き'))}
					{/if}
					{#if field.artworkStyle === 'cd'}
						<label>{tr('CD player design', 'CDプレーヤーのデザイン')}
							<InlineChoice label={tr('CD player design', 'CDプレーヤーのデザイン')} selected={field.cdDesign ?? 'clear'}>
								<select value={field.cdDesign ?? 'clear'}
									onchange={(event) => change({ cdDesign: event.currentTarget.value as Section['cdDesign'] })}>
									<option value="clear">{tr('Clear lid', '透明なふた')}</option>
									<option value="portable">{tr('Portable', 'ポータブル')}</option>
								</select>
							</InlineChoice>
						</label>
						<label class="check"><input type="checkbox" role="switch" checked={field.spinArtwork ?? true}
							onchange={(e) => change({ spinArtwork: e.currentTarget.checked })} />
							{tr('Spin CD', 'CDを回転')}
						</label>
					{/if}
					<label>{tr('Media label', 'メディアのラベル')}
						<InlineChoice selected={field.mediaLabel ?? 'artwork'}>
							<select value={field.mediaLabel ?? 'artwork'}
								onchange={(e) => change({ mediaLabel: e.currentTarget.value === 'track' ? 'track' : 'artwork' })}>
								<option value="artwork">{uiText('Album artwork')}</option>
								<option value="track">{tr('Track and artist', '曲名とアーティスト')}</option>
							</select>
						</InlineChoice>
					</label>
				</div>
			{:else}
				<div class="styles">
					{#each ['deckDesign', 'armDesign'] as key (key)}
						{@const design = key as 'deckDesign' | 'armDesign'}
						<label>{design === 'deckDesign' ? tr('Deck design', 'デッキのデザイン') : tr('Tonearm design', 'トーンアームのデザイン')}
							<InlineChoice selected={field[design] ?? 'classic'}>
								<select value={field[design] ?? 'classic'} onchange={(e) => change({ [design]: e.currentTarget.value })}>
									<option value="classic">{tr('Original', 'オリジナル')}</option>
									<option value="listening-room">{tr('DN Listening Room', 'DN リスニングルーム')}</option>
									{#if design === 'deckDesign'}<option value="halo">{tr('Halo', 'ヘイロー')}</option>{/if}
								</select>
							</InlineChoice>
						</label>
					{/each}
					<RecordSpeedWheel value={field.recordSpeed ?? defaultRecordRpm} onchange={(recordSpeed) => change({ recordSpeed })} />
					<label>{tr('Record artwork', 'レコードのアートワーク')}
						<InlineChoice label={tr('Record artwork', 'レコードのアートワーク')} selected={field.recordCoverage ?? 'label'}>
							<select value={field.recordCoverage ?? 'label'} onchange={(e) => change({ recordCoverage: e.currentTarget.value as Section['recordCoverage'] })}>
								<option value="label">{tr('Center label', '中央のラベル')}</option>
								<option value="full">{tr('Full record', 'レコード全面')}</option>
							</select>
						</InlineChoice>
					</label>
					<label class="check"><input type="checkbox" role="switch" checked={field.spinArtwork ?? true}
						onchange={(e) => change({ spinArtwork: e.currentTarget.checked })} />
						{tr('Spin artwork with record', 'レコードと一緒に回転')}
					</label>
				</div>
			{/if}
			{#if field.artworkStyle === 'cassette'}{@render haptics(tr('Knob click feedback', 'ノブのクリック感'))}{/if}
		{/if}
	</details>
{/if}
{#if hasIcon}
	<details>
		<summary
			>{uiText('Style')}<small
				>{uiText(keys.find(([id]) => id === effectiveKey)?.[1] ?? 'Outline')}</small
			></summary
		>
		<div class="variants" role="group" aria-label={uiText('Button style')}>
			{#if defaultKey}
				<button
					aria-pressed={!field.buttonStyle}
					onclick={() => change({ buttonStyle: undefined })}
				>
					<span class="key-sample" data-key={defaultKey}><Play size={14} /></span>
					{tr('Match player', 'プレーヤーに合わせる')}
				</button>
			{/if}
			{#each keys as [id, label] (id)}
				<button
					aria-pressed={(field.buttonStyle ?? (defaultKey ? undefined : 'outline')) === id}
					onclick={() => change({ buttonStyle: id })}
				>
					<span class="key-sample" data-key={id}><Play size={14} /></span>{uiText(label)}
				</button>
			{/each}
		</div>
		{#if hasButtonFace}
			<div class="styles">
				{@render orientation('buttonOrientation', tr('Key orientation', 'キーの向き'), true)}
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
			{#each [{ key: 'buttonColor', label: tr('Button face', 'ボタンの表面') }, { key: 'buttonIconColor', label: tr('Icon color', 'アイコンの色') }] as color (color.key)}
				{@const key = color.key as 'buttonColor' | 'buttonIconColor'}
				{#if key !== 'buttonColor' || hasButtonFace}
					{@render colorPalette(key, color.label)}
				{/if}
			{/each}
		</div>
	</details>
{/if}
{#if field.rotary && ['player-volume', 'player-timeline', 'player-seek'].includes(field.id)}
	{@const diameter = field.knobSize ?? field.iconSize ?? (field.id === 'player-volume' ? 48 : 38)}
	<details><summary>{tr('Knob size', 'ノブのサイズ')}<small>{field.iconMode === 'fill' ? tr('Fill tile', 'タイルに合わせる') : diameter + ' px'}</small></summary>
		<div class="styles">
			<label>{tr('Knob sizing', 'ノブのサイズ指定')}
				<InlineChoice selected={field.iconMode ?? 'fixed'}>
					<select value={field.iconMode ?? 'fixed'} onchange={(e) => change({ iconMode: e.currentTarget.value as Section['iconMode'] })}>
						<option value="fixed">{tr('Fixed size', '固定サイズ')}</option>
						<option value="fill">{tr('Fill tile', 'タイルに合わせる')}</option>
					</select>
				</InlineChoice>
			</label>
			{#if field.iconMode !== 'fill'}
				<label>{tr('Diameter (px)', '直径（px）')}<input type="number" min="12" max="512"
					value={diameter} onchange={(e) => change({ knobSize: number(e.currentTarget, 12, 512) })} /></label>
			{/if}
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
	<summary>{uiText('Label')}</summary>
	<div class="styles label-settings">
		<label class="check visibility"><input type="checkbox" role="switch" checked={labelShown}
			onchange={(e) => change({ showLabel: e.currentTarget.checked, labelName, title: '' })} />
			{tr('Show label', 'ラベルを表示')}</label>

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
{#if isPlayerMetadata(field.id) || ['player-heading', 'player-elapsed', 'player-duration', 'player-remaining'].includes(field.id)}
	<details>
		<summary>{tr('Information style', '情報のスタイル')}</summary>
		<div class="styles">
			{@render orientation('textOrientation', tr('Text orientation', 'テキストの向き'))}
			<label>{tr('Text finish', 'テキストの仕上げ')}
				<InlineChoice selected={field.infoStyle ?? 'plain'}>
					<select value={field.infoStyle ?? 'plain'}
						onchange={(e) => change({ infoStyle: e.currentTarget.value as Section['infoStyle'] })}>
						<option value="plain">{uiText('Standard')}</option>
						<option value="display">{tr('Backlit display', 'バックライト表示')}</option>
						<option value="engraved">{tr('Engraved lettering', '刻印文字')}</option>
						<option value="label">{tr('Printed label', '印刷ラベル')}</option>
						<option value="sleeve">{tr('Compact sleeve text', 'コンパクトなスリーブ文字')}</option>
					</select>
				</InlineChoice>
			</label>
		</div>
	</details>
{/if}
{#if field.id === 'player-seek' || field.id === 'player-timeline'}
	<details>
		<summary>{uiText('Style')}</summary>
		<div class="styles">
			<label>{uiText('Seek bar style')}<InlineChoice selected={field.rotary ? 'rotary' : field.seekStyle ?? 'standard'}>
				<select value={field.rotary ? 'rotary' : field.seekStyle ?? 'standard'}
					onchange={(e) => change(e.currentTarget.value === 'rotary' ? { rotary: true }
						: { rotary: false, seekStyle: e.currentTarget.value as Section['seekStyle'] })}>
					<option value="rotary">{tr('Rotary knob', '回転ノブ')}</option><option value="standard">{uiText('Standard')}</option><option value="animated"
							>{uiText('Animated')}</option
						><option value="waveform">{uiText('Waveform')}</option>
						<option value="fader">{tr('Fader', 'フェーダー')}</option>
						<option value="meter">{tr('Segmented meter', 'セグメントメーター')}</option>
						<option value="glow">{tr('Glowing rail', '光るレール')}</option>
						<option value="lcd">{tr('LCD display', 'LCDディスプレイ')}</option></select
					></InlineChoice
				></label
			>
			{@render knobStyle()}
			{#if !field.rotary && field.seekStyle === 'fader'}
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
						role="switch"
						checked={field[property] ?? property !== 'showRemaining'}
						onchange={(e) => change({ [property]: e.currentTarget.checked })}
					/>{uiText(label)}</label
				>{/each}
		</div>
		{@render controlColors()}
		{#if field.rotary}{@render haptics(tr('Knob click feedback', 'ノブのクリック感'))}{/if}
	</details>
{/if}
{#if field.id === 'player-volume'}
	<details>
		<summary>{uiText('Style')}</summary>
		<div class="styles">
			<label>{tr('Volume control', '音量調整')}
				<InlineChoice selected={field.rotary ? 'rotary' : 'slider'}>
					<select value={field.rotary ? 'rotary' : 'slider'} onchange={(e) => change({ rotary: e.currentTarget.value === 'rotary' })}>
						<option value="slider">{tr('Slider', 'スライダー')}</option>
						<option value="rotary">{tr('Rotary knob', '回転ノブ')}</option>
					</select>
				</InlineChoice>
			</label>
			{@render knobStyle()}
		</div>
		{@render controlColors()}
		{#if field.rotary}{@render haptics(tr('Knob click feedback', 'ノブのクリック感'))}{/if}
	</details>
{/if}
{#if field.id === 'player-lyrics'}<details>
		<summary>{tr('Lyrics behavior', '歌詞の動作')}</summary>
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
					role="switch"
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
	.artwork-styles button {
		display: grid;
		grid-template-rows: 22px 1fr;
		justify-items: center;
		align-content: start;
		align-items: start;
		padding-top: .55rem;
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
	.key-sample[data-key='piano'] {
		width: 1.25rem;
		height: 1.65rem;
		border-radius: 3px;
		background: linear-gradient(#6b797f, #293439 78%, #11191c 81%);
		color: #fff;
	}
	.key-sample[data-key='lit'] {
		border-radius: 36%;
		background: radial-gradient(ellipse at 40% 30%, #52868d, #152a38);
		color: #dcfff0;
		box-shadow: inset 0 0 0 1px #a0e0d2, 0 0 5px #a0e0d266;
	}
	.key-sample[data-key='keycap'] {
		border-radius: 2px;
		background: linear-gradient(#929695, #303c3f 87%, #10181d 88%);
		color: #fff2e0;
	}
	.key-sample[data-key='glass'] {
		border-radius: 999px;
		background: linear-gradient(#d2e9fb5c, #4a67862e);
		box-shadow: inset 0 0 0 1px #b1c9db70;
	}
	.key-sample[data-key='glass-round'] {
		width: 1.45rem;
		height: 1.45rem;
		border-radius: 50%;
		background: linear-gradient(#ffffff45, #17232ed9);
		box-shadow: inset 0 0 0 1px #eef6ff70;
	}
	.key-sample[data-key='push'] {
		border-radius: 3px;
		background: linear-gradient(#e8e3d6, #aaa99f 84%, #73716c 85%);
		box-shadow: 0 2px 0 #141719, 0 0 0 1px #060709;
		color: #1e2223;
	}
	.key-sample[data-key='recessed'] {
		border-radius: 50%;
		background: linear-gradient(145deg, #737b7d, #272d2e 70%);
		box-shadow: inset 0 1px 1px #c3c8c766, 0 0 0 2px #0b1012;
		color: #f3f1e8;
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
	.styles.label-settings { grid-template-columns: 1fr; overflow-anchor: none; }
	.styles .visibility { align-self: start; }
	.palette { min-width: 0; margin: 0; border: 1px solid var(--line); border-radius: .75rem; padding: .6rem; }
	.swatches { display: flex; gap: .3rem; flex-wrap: wrap; margin-block: .3rem .6rem; }
	.swatches button { min-width: 2rem; min-height: 2rem; border-radius: .5rem; border: 1px solid var(--line); }
	.swatch { background: var(--shade); }
	.swatches [aria-pressed='true'] { outline: 2px solid var(--accent); outline-offset: 1px; }
</style>
