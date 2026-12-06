<script lang="ts">
	import { uiText, uiFormat, tr } from '../i18n';

	import { onMount } from 'svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import WebPaletteImport from './WebPaletteImport.svelte';
	import { Check, Palette } from '@lucide/svelte';
	import type { Session } from '../connection';
	import {
		accountTheme,
		chooseAccountTheme,
		choosePopularityFlames,
		refreshAccountTheme,
		setAccountThemeFollow
	} from './accountTheme';
	import {
		asTheme,
		albumSheetColor,
		artworkColorScope,
		saveArtworkScope,
		labels,
		presets,
		readTheme,
		restoreTheme,
		savedCustom,
		saveTheme,
		type Selection,
		type Theme
	} from './theme';
	let { session = null }: { session?: Session | null } = $props();
	const modes = ['dark', 'light', 'midnight', 'system'] as const;
	const initial = restoreTheme();
	let selected = $state<Selection>(initial),
		draft = $state(JSON.stringify(asTheme(initial), null, 2)),
		lastCustom = $state(savedCustom());
	let feedback = $state(''),
		error = $state(''),
		matchesLight = $state(false);
	// A listener can import an edited preset under its original name.
	function matchingPreset(theme: Theme) {
		const preset = presets.find((item) => item.name === theme.name);
		if (!preset) return;
		const canonical = (item: Theme) => JSON.stringify(readTheme(JSON.stringify(item)));
		return canonical(preset) === canonical(theme) ? preset : undefined;
	}
	const selectedPreset = $derived(
		selected.mode === 'custom' ? matchingPreset(selected.theme) : undefined
	);
	const importedTheme = $derived(lastCustom && !matchingPreset(lastCustom) ? lastCustom : null);
	const active = $derived(session ? $accountTheme : null);
	const account = $derived(active?.appearance?.theme);
	const currentCss = $derived(active?.appearance?.custom_css?.text ?? '');
	const saving = $derived(active?.saving ?? false);
	let accountMessage = $state('');
	let appliedChoice = '';
	$effect(() => {
		const choice = active?.selection;
		if (!active || !choice) return;
		lastCustom = active.custom ?? null;
		const serialized = JSON.stringify(choice);
		if (serialized !== appliedChoice) {
			appliedChoice = serialized;
			selected = choice;
			draft = JSON.stringify(asTheme(choice), null, 2);
		}
	});
	onMount(() => {
		const media = matchMedia('(prefers-color-scheme: light)');
		matchesLight = media.matches;
		const update = () => {
			matchesLight = media.matches;
			if (selected.mode === 'system') draft = JSON.stringify(asTheme(selected), null, 2);
		};
		media.addEventListener('change', update);
		return () => media.removeEventListener('change', update);
	});
	async function choose(value: Selection) {
		try {
			if (active) {
				await chooseAccountTheme(value);
				accountMessage = '';
				feedback = '';
				error = '';
				return;
			}
			saveTheme(value);
			selected = value;
			draft = JSON.stringify(asTheme(value), null, 2);
			if (value.mode === 'custom') lastCustom = value.theme;
			feedback = `Applied ${value.mode === 'custom' ? value.theme.name : labels[value.mode]}.`;
			error = '';
			accountMessage = '';
		} catch (cause) {
			feedback = '';
			error = cause instanceof Error ? cause.message : 'Could not save this theme.';
		}
	}
	function importTheme() {
		let theme: Theme;
		try {
			theme = readTheme(draft);
		} catch (cause) {
			feedback = '';
			error =
				cause instanceof SyntaxError
					? 'Enter valid JSON.'
					: cause instanceof Error
						? cause.message
						: 'Could not read this theme.';
			return;
		}
		choose({ mode: 'custom', theme });
	}
	async function saveAccount() {
		await chooseAccountTheme(selected, true);
		if (!$accountTheme?.error) accountMessage = 'Account theme saved.';
	}
	function follow(value: boolean) {
		try {
			setAccountThemeFollow(value);
			error = accountMessage = '';
		} catch (cause) {
			error = cause instanceof Error ? cause.message : 'Could not save this theme.';
		}
	}
</script>

<section class="settings-stack" data-part="theme-settings" aria-label={uiText('Theme settings')}>
	<h2>{uiText('DroppedNeedle themes')}</h2>
	<p>
		{uiText(
			'These four themes are available in OtoHari and on the web. Turn on Follow account theme to keep them in sync.'
		)}
	</p>
	{#if active}
		<label class="artwork-setting">
			<span>{tr('Follow account theme', 'アカウントテーマに合わせる')}</span>
			<input
				type="checkbox"
				disabled={saving}
				checked={active.follow}
				onchange={(event) => follow(event.currentTarget.checked)}
			/>
		</label>
	{/if}
	<div class="modes" role="group" aria-label={uiText('DroppedNeedle themes')}>
		{#each modes as mode (mode)}{@const resolved =
				mode === 'system' ? (matchesLight ? 'light' : 'dark') : mode}
			{@const palette = asTheme({ mode: resolved })}
			<button
				class="choice"
				aria-label={uiText(labels[mode])}
				disabled={saving}
				aria-pressed={selected.mode === mode}
				onclick={() => choose({ mode })}
				><span
					class="swatch"
					style:background={palette.colors.bg}
					style:color={palette.colors.accent}
					style:border-block-end-color={albumSheetColor(resolved)}
					aria-hidden="true">Aa</span
				>{uiText(labels[mode])}{#if selected.mode === mode}<Check
						size={16}
						aria-hidden="true"
					/>{/if}</button
			>
		{/each}
	</div>
	{#if selected.mode === 'dark' || selected.mode === 'midnight'}<p>
			{tr(
				'Dark uses cream album track lists. Midnight uses dark green track lists. Both use the same lime accent.',
				'ダークではアルバムの曲一覧がクリーム色、ミッドナイトでは深緑になります。アクセントはどちらもライム色です。'
			)}
		</p>{/if}
	{#if selected.mode === 'system'}<p>
			{uiFormat('Following this device’s {mode} setting.', {
				mode: uiText(matchesLight ? 'light' : 'dark')
			})}
		</p>{/if}
	<h2>{tr('OtoHari themes', 'OtoHari のテーマ')}</h2>
	<label id="theme-artwork" class="artwork-setting artwork-colors">
		<span><Palette size={20} aria-hidden="true" />{uiText('Album artwork background')}</span>
		<InlineChoice selected={$artworkColorScope} label={uiText('Album artwork background')}
			><select
				aria-label={uiText('Album artwork background')}
				value={$artworkColorScope}
				onchange={(e) => saveArtworkScope(e.currentTarget.value)}
			>
				<option value="off">{uiText('Off')}</option>
				<option value="player">{uiText('Cover colors (Now Playing)')}</option>
				<option value="app">{uiText('Cover colors (entire app)')}</option>
				<option value="frosted">{uiText('Frosted glass (Now Playing)')}</option>
				<option value="frosted-app">{uiText('Frosted glass (entire app)')}</option>
			</select></InlineChoice
		>
	</label>
	<p>{uiText('Artwork backgrounds and OtoHari themes apply only on this device.')}</p>
	<div class="modes" role="group" aria-label={tr('OtoHari themes', 'OtoHari のテーマ')}>
		{#each presets as theme (theme.name)}
			<button
				class="choice"
				aria-label={theme.name}
				aria-pressed={selectedPreset === theme}
				disabled={saving}
				onclick={() => choose({ mode: 'custom', theme })}
			>
				<span
					class="swatch"
					style:background={theme.colors.bg}
					style:color={theme.colors.accent}
					style:border-block-end-color={theme.colors.raised}
					aria-hidden="true">Aa</span
				>
				{theme.name}
				{#if selectedPreset === theme}<Check size={16} aria-hidden="true" />{/if}
			</button>
		{/each}
	</div>
	<details id="theme-sharing" class="settings-disclosure" data-surface="panel">
		<summary>{uiText('Edit or share theme')}</summary>
		{#if importedTheme && selected.mode !== 'custom'}
			<button
				class="text-button"
				onclick={() => importedTheme && choose({ mode: 'custom', theme: importedTheme })}
			>
				{uiText('Use custom theme')}
				{importedTheme.name}
			</button>
		{/if}
		<p>
			{uiText(
				'Copy the JSON to share your colors, spacing and typeface. Paste a theme here to use it on this device.'
			)}
		</p>
		<label for="theme-json">{uiText('Theme JSON')}</label><textarea
			id="theme-json"
			rows="8"
			spellcheck="false"
			bind:value={draft}
		></textarea><button class="secondary" onclick={importTheme}>{uiText('Apply theme')}</button>
	</details>
	{#if feedback}<p role="status">{feedback}</p>{/if}{#if error}<p role="alert">{error}</p>{/if}
	{#if session}<h2>{uiText('DroppedNeedle account')}</h2>
		{#if active?.appearance?.track_popularity_flames}
			<label class="artwork-setting"><span>{uiText('Popular track flames')}</span>
				<InlineChoice selected={active.appearance.track_popularity_flames} label={uiText('Popular track flames')}>
					<select aria-label={uiText('Popular track flames')} disabled={saving} value={active.appearance.track_popularity_flames}
						onchange={(e) => void choosePopularityFlames(e.currentTarget.value)}>
						<option value="off">{uiText('Off')}</option>
						<option value="standouts">{uiText('Album standouts')}</option>
						<option value="all">{uiText('All flames')}</option>
					</select>
				</InlineChoice>
			</label>
			<p>{uiText('Album flames use ListenBrainz counts. This setting also applies on DN web.')}</p>
		{/if}
		{#if account !== undefined}<p>
				{account
					? 'Account theme: ' + labels[account] + '.'
					: uiText('Your account uses the default Dark theme.')}
			</p>
			<div class="account-tools">
				{#if !active?.follow && selected.mode !== 'custom'}<button
						class="secondary"
						disabled={saving || selected.mode === account}
						onclick={saveAccount}>{uiText('Save device theme to account')}</button
					>{:else if selected.mode === 'custom'}<p>
						{uiText(
							'Custom theme JSON is stored on this device. Choose a built-in theme to save it to your account.'
						)}
					</p>{/if}
			</div>
			<WebPaletteImport
				{session}
				css={currentCss}
				mode={account ?? 'dark'}
				onapply={(theme) => choose({ mode: 'custom', theme })}
			/>{:else if !active?.error}<p role="status">{uiText('Loading account theme…')}</p>{/if}
		{#if active?.error}<p role="alert">{active.error}</p>
			<button class="text-button" disabled={saving} onclick={refreshAccountTheme}
				>{uiText('Reload account theme')}</button
			>{/if}
		{#if accountMessage}<p role="status">{accountMessage}</p>{/if}
	{/if}
</section>

<style>
	.modes {
		display: grid;
		grid-template-columns: repeat(2, minmax(0, 1fr));
		gap: 0.5rem;
	}
	.choice {
		display: flex;
		align-items: center;
		gap: 0.5rem;
		min-height: 48px;
		padding: 0.45rem 0.6rem;
		border: 1px solid var(--line);
		border-radius: var(--radius);
		background: var(--surface);
		text-align: left;
	}
	.choice[aria-pressed='true'] {
		border-color: var(--dn-focus);
		outline: 1px solid var(--dn-focus);
	}
	.swatch {
		border: 1px solid var(--line);
		border-block-end-width: 5px;
		border-radius: 0.25rem;
		font-weight: 700;
		padding: 0.18rem 0.32rem;
	}
	.choice :global(svg) {
		margin-inline-start: auto;
	}
	label,
	textarea {
		display: block;
	}
	label {
		margin-top: 0.6rem;
	}
	label.artwork-setting {
		display: flex;
		align-items: center;
		justify-content: space-between;
		flex-wrap: wrap;
		gap: 0.4rem 1rem;
	}
	.artwork-colors {
		padding: 0.6rem;
		border-radius: var(--radius);
		background: var(--surface);
	}
	.artwork-colors > span {
		display: inline-flex;
		align-items: center;
		gap: 0.5rem;
		font-weight: 600;
	}
	.artwork-colors :global(svg.lucide-palette) {
		color: var(--dn-action);
	}
	textarea {
		width: 100%;
		resize: vertical;
		margin-block: 0.35rem 0.6rem;
		font-family: ui-monospace, monospace;
	}
	.account-tools {
		display: flex;
		gap: 0.6rem;
		flex-wrap: wrap;
	}
	section > p {
		color: var(--muted);
	}
</style>
