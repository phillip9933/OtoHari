<script lang="ts">
	import { uiText, uiFormat } from '../i18n';
	import { onMount } from 'svelte';
	import { Check, Palette } from '@lucide/svelte';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { getJson, DnError, type Session } from '../connection';
	import { accountTheme, chooseDeviceTheme, refreshAccountTheme } from './accountTheme';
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
	type CssSave = components['schemas']['CssSave'];
	type SavedStyle = { id: number | 'current'; label: string; theme: Theme };
	let deviceChoice = $state(restoreTheme()),
		deviceCustom = $state(savedCustom()),
		matchesLight = $state(false),
		draft = $state(''),
		error = $state(''),
		feedback = $state('');
	const active = $derived($accountTheme?.session === session ? $accountTheme : null);
	const selected = $derived(active?.selection ?? deviceChoice);
	const localCustom = $derived(active ? active.custom : deviceCustom);
	const ready = $derived(!session || active?.ready);
	const hasAppearance = $derived(!!active?.appearance);
	let history = $state.raw<CssSave[]>([]),
		historyError = $state(false),
		saved = $state.raw<SavedStyle[]>([]),
		importError = $state(false),
		reload = $state(0);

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

	$effect(() => {
		const owner = session;
		void reload;
		if (!owner || !hasAppearance) return;
		const controller = new AbortController();
		// Refresh saved styles on entry or retry, independently of live DN preference updates.
		void getJson<CssSave[]>(owner, '/api/v3/me/appearance/css-saves', controller.signal)
			.then((rows) => {
				if (!controller.signal.aborted) {
					history = rows;
					historyError = false;
				}
			})
			.catch((cause) => {
				if (!controller.signal.aborted)
					historyError = !(cause instanceof DnError && [404, 405].includes(cause.status));
			});
		return () => controller.abort();
	});

	const accountPalette = $derived(active?.appearance?.theme);
	const accountCss = $derived(active?.appearance?.custom_css?.text ?? '');
	$effect(() => {
		const mode = isMode(accountPalette) ? accountPalette : 'dark',
			css = accountCss,
			rows = history;
		const sources = [
			{ id: 'current' as const, css, label: uiText('Current DN style') },
			...rows.map((row) => ({
				id: row.id,
				css: row.css,
				label: uiFormat('DN style {date} · #{id}', {
					date: new Date(row.saved_at).toLocaleDateString(),
					id: row.id
				})
			}))
		];
		if (!sources.some((source) => source.css.trim())) {
			saved = [];
			importError = false;
			return;
		}
		let open = true;
		void import('./webPalette')
			.then(({ reviewPalette }) => {
				if (!open) return;
				const base = asTheme({ mode }).base ?? 'dark';
				const seen = new Set<string>();
				importError = false;
				saved = sources.flatMap((source) => {
					if (!source.css.trim() || seen.has(source.css)) return [];
					seen.add(source.css);
					try {
						for (const palette of new Set([base, 'dark', 'light', 'midnight'] as const)) {
							const review = reviewPalette(source.css, palette);
							if (!review.applied.length) continue;
							review.theme.name =
								source.id === 'current' ? 'Current DN style' : 'DN style #' + source.id;
							return [{ id: source.id, label: source.label, theme: review.theme }];
						}
					} catch {
						importError = true;
					}
					return [];
				});
			})
			.catch(() => {
				if (open) importError = true;
			});
		return () => {
			open = false;
		};
	});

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
				!saved.some((entry) => sameTheme(entry.theme, theme))
		)
	);

	function choose(value: Selection, imported = false) {
		try {
			if (session) chooseDeviceTheme(value, imported);
			else {
				saveTheme(value);
				deviceChoice = value;
				if (imported && value.mode === 'custom') deviceCustom = value.theme;
			}
			feedback = uiFormat('Applied {theme}.', {
				theme: value.mode === 'custom' ? value.theme.name : uiText(labels[value.mode])
			});
			error = '';
		} catch (cause) {
			feedback = '';
			error = cause instanceof Error ? cause.message : 'Could not save this theme.';
		}
	}
	function importTheme() {
		try {
			choose({ mode: 'custom', theme: readTheme(draft) }, true);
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
		{#each saved as { id, label, theme } (id)}
			{@render option(label, theme, !!chosenCustom && sameTheme(chosenCustom, theme), () =>
				choose({ mode: 'custom', theme })
			)}
		{/each}
	</div>
	{#if historyError || importError || (!hasAppearance && active?.error)}
		<p role="status">{uiText('Some saved DN themes could not be loaded.')}</p>
		<button
			class="text-button"
			onclick={() => {
				reload++;
				void refreshAccountTheme();
			}}>{uiText('Reload saved styles')}</button
		>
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
