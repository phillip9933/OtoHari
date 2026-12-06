<script lang="ts">
	import { uiText, uiFormat } from '../i18n';
	import { onDestroy, onMount } from 'svelte';
	import { Check, Download, Palette } from '@lucide/svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import type { Session } from '../connection';
	import {
		accountTheme,
		chooseDeviceTheme,
		readAccountAppearance,
		type ThemeCopy
	} from './accountTheme';
	import {
		asTheme,
		artworkColorScope,
		isMode,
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
	let deviceChoice = $state(restoreTheme()),
		deviceCustom = $state(savedCustom()),
		matchesLight = $state(false),
		draft = $state(''),
		error = $state(''),
		feedback = $state('');
	const active = $derived($accountTheme?.session === session ? $accountTheme : null);
	const selected = $derived(active?.selection ?? deviceChoice);
	const localCustom = $derived(active ? active.custom : deviceCustom);
	const profile = $derived(active?.profile);
	const ready = $derived(!session || active?.ready);
	let importing = $state(false);
	let importRequest: AbortController | undefined;
	onDestroy(() => importRequest?.abort());

	$effect(() => {
		draft = JSON.stringify(asTheme(selected), null, 2);
	});
	onMount(() => {
		const media = matchMedia('(prefers-color-scheme: light)');
		const update = () => {
			matchesLight = media.matches;
			if (selected.mode === 'system') draft = JSON.stringify(asTheme(selected), null, 2);
		};
		update();
		media.addEventListener('change', update);
		return () => media.removeEventListener('change', update);
	});

	async function importProfileTheme() {
		const owner = session;
		if (!owner || !ready || importing) return;
		const request = new AbortController();
		importRequest = request;
		importing = true;
		error = feedback = '';
		try {
			const appearance = await readAccountAppearance(owner, request.signal);
			if (request.signal.aborted || session !== owner) return;
			const mode = isMode(appearance.theme) ? appearance.theme : undefined;
			const css = appearance.custom_css?.enabled ? appearance.custom_css.text : '';
			if (css.trim()) {
				const { reviewPalette } = await import('./webPalette');
				if (request.signal.aborted || session !== owner) return;
				const base = asTheme({ mode: mode ?? 'dark' }).base ?? 'dark';
				const { applied, theme } = reviewPalette(css, base);
				if (applied.length) {
					theme.name = 'DN profile theme';
					choose({ mode: 'custom', theme }, 'profile');
					return;
				}
				error = uiText('Your DN profile has no custom styling OtoHari can import.');
			} else if (mode) {
				choose({ mode });
			} else {
				error = uiText('Choose a theme in your DN profile first.');
			}
		} catch (cause) {
			if (!request.signal.aborted && session === owner)
				error = cause instanceof Error ? cause.message : uiText('Could not import your DN theme.');
		} finally {
			if (!request.signal.aborted) importing = false;
		}
	}

	function sameTheme(a: Theme, b: Theme) {
		return (
			JSON.stringify(readTheme(JSON.stringify(a))) === JSON.stringify(readTheme(JSON.stringify(b)))
		);
	}
	const chosenCustom = $derived(selected.mode === 'custom' ? selected.theme : null);
	const otherLocal = $derived(
		[localCustom, chosenCustom].filter(
			(theme, index): theme is Theme =>
				!!theme &&
				(index === 0 || !localCustom || !sameTheme(theme, localCustom)) &&
				!presets.some((preset) => sameTheme(preset, theme)) &&
				(!profile || !sameTheme(profile, theme))
		)
	);

	function choose(value: Selection, copy?: ThemeCopy) {
		try {
			if (session) chooseDeviceTheme(value, copy);
			else {
				saveTheme(value);
				deviceChoice = value;
				if (copy && value.mode === 'custom') deviceCustom = value.theme;
			}
			feedback = uiFormat('Applied {theme}.', {
				theme:
					value.mode === 'custom'
						? profile && sameTheme(value.theme, profile)
							? uiText('DN profile theme')
							: value.theme.name
						: uiText(labels[value.mode])
			});
			error = '';
		} catch (cause) {
			feedback = '';
			error = cause instanceof Error ? cause.message : 'Could not save this theme.';
		}
	}
	function importTheme() {
		try {
			choose({ mode: 'custom', theme: readTheme(draft) }, 'custom');
		} catch (cause) {
			feedback = '';
			error =
				cause instanceof SyntaxError
					? 'Enter valid JSON.'
					: cause instanceof Error
						? cause.message
						: 'Could not read this theme.';
		}
	}
</script>

{#snippet option(label: string, palette: Theme, pressed: boolean, apply: () => void)}
	<button class="settings-entry" disabled={!ready} aria-pressed={pressed} onclick={apply}>
		<span
			class="swatch"
			style:background={palette.colors.bg}
			style:color={palette.colors.accent}
			style:border-block-end-color={palette.colors.raised}
			aria-hidden="true">Aa</span
		>
		<span>{label}</span>
		{#if pressed}<Check size={18} aria-hidden="true" />{/if}
	</button>
{/snippet}

<section class="settings-stack" data-part="theme-settings" aria-label={uiText('Theme settings')}>
	<label id="theme-artwork" class="artwork-colors">
		<span><Palette size={20} aria-hidden="true" />{uiText('Album artwork background')}</span>
		<InlineChoice selected={$artworkColorScope} label={uiText('Album artwork background')}>
			<select
				aria-label={uiText('Album artwork background')}
				value={$artworkColorScope}
				onchange={(e) => saveArtworkScope(e.currentTarget.value)}
			>
				<option value="off">{uiText('Off')}</option>
				<option value="player">{uiText('Cover colors (Now Playing)')}</option>
				<option value="app">{uiText('Cover colors (entire app)')}</option>
				<option value="frosted">{uiText('Frosted glass (Now Playing)')}</option>
				<option value="frosted-app">{uiText('Frosted glass (entire app)')}</option>
			</select>
		</InlineChoice>
	</label>
	<div class="settings-list" data-surface="panel" role="group" aria-label={uiText('Device themes')}>
		{#each modes as mode (mode)}
			{@render option(
				uiText(labels[mode]),
				asTheme({ mode: mode === 'system' ? (matchesLight ? 'light' : 'dark') : mode }),
				selected.mode === mode,
				() => choose({ mode })
			)}
		{/each}
		{#each presets as theme (theme.name)}
			{@render option(theme.name, theme, !!chosenCustom && sameTheme(chosenCustom, theme), () =>
				choose({ mode: 'custom', theme })
			)}
		{/each}
		{#each otherLocal as theme}
			{@render option(theme.name, theme, !!chosenCustom && sameTheme(chosenCustom, theme), () =>
				choose({ mode: 'custom', theme })
			)}
		{/each}
		{#if profile}
			{@render option(
				uiText('DN profile theme'),
				profile,
				!!chosenCustom && sameTheme(chosenCustom, profile),
				() => choose({ mode: 'custom', theme: profile })
			)}
		{/if}
	</div>
	{#if session}
		<button
			class="secondary profile-import"
			disabled={!ready || importing}
			onclick={importProfileTheme}
		>
			<Download size={18} aria-hidden="true" />
			{uiText(importing ? 'Importing theme…' : 'Import from DN profile')}
		</button>
	{/if}
	<details id="theme-sharing" class="settings-disclosure" data-surface="panel">
		<summary>{uiText('Edit or share theme')}</summary>
		<p>
			{uiText(
				'Copy the JSON to share your colors, spacing and typeface. Paste a theme here to use it on this device.'
			)}
		</p>
		<label for="theme-json">{uiText('Theme JSON')}</label>
		<textarea id="theme-json" rows="8" spellcheck="false" bind:value={draft}></textarea>
		<button class="secondary" disabled={!ready} onclick={importTheme}
			>{uiText('Apply theme')}</button
		>
	</details>
	{#if feedback}<p role="status">{feedback}</p>{/if}
	{#if error}<p role="alert">{error}</p>{/if}
</section>

<style>
	.settings-entry .swatch {
		flex: none;
		border: 1px solid var(--line);
		border-block-end-width: 4px;
		border-radius: 0.25rem;
		font-weight: 700;
		padding: 0.15rem 0.35rem;
	}
	.settings-entry[aria-pressed='true'] {
		color: var(--dn-action);
	}
	.profile-import {
		justify-self: start;
	}
	.artwork-colors {
		display: flex;
		align-items: center;
		justify-content: space-between;
		flex-wrap: wrap;
		gap: 0.4rem 1rem;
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
	.artwork-colors :global(svg) {
		color: var(--dn-action);
	}
	label[for='theme-json'] {
		display: block;
		margin-top: 0.6rem;
	}
	textarea {
		display: block;
		width: 100%;
		resize: vertical;
		margin-block: 0.35rem 0.6rem;
		font-family: ui-monospace, monospace;
	}
</style>
