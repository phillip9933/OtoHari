<script lang="ts">
	import { uiText } from '../i18n';
	import { Capacitor } from '@capacitor/core';
	import type { Section } from '../boards/layout';
	import PlayerActionFace from './PlayerActionFace.svelte';
	import {
		Cast,
		Check,
		ChevronRight,
		Eye,
		EyeOff,
		RefreshCw,
		Settings2,
		Smartphone,
		Speaker as SpeakerIcon
	} from '@lucide/svelte';
	import PlayerSheet from './PlayerSheet.svelte';
	import SonosControls from './SonosControls.svelte';
	import { airplay, nativeOutput as player } from './native';
	import {
		hiddenSpeakers,
		scanSpeakers,
		setHiddenSpeakers,
		type Speaker,
		type HiddenSpeaker
	} from './speakerPicker';

	let {
		compact = false,
		settingsEntry = false,
		breadcrumb,
		section
	}: {
		compact?: boolean;
		settingsEntry?: boolean;
		breadcrumb?: string;
		section?: Section;
	} = $props();
	const extrasId = $props.id();
	const android = Capacitor.getPlatform() === 'android';
	const ios = Capacitor.getPlatform() === 'ios';
	let open = $state(false),
		choosing = $state(false),
		scanning = $state({ cast: false, network: false, current: false });
	const searching = $derived(scanning.cast || scanning.network || scanning.current);
	let output = $state<{ destination: string; key?: string }>();
	let speakers = $state.raw<Speaker[]>([]);
	let hidden = $state.raw<HiddenSpeaker[]>([]);
	let showHidden = $state(false),
		advanced = $state(false);
	let error = $state(''),
		discoveryError = $state('');
	let revision = 0;
	const visible = $derived(
		speakers.filter((s) => selected(s) || !hidden.some((h) => h.key === s.key))
	);
	function selected(s: Speaker) {
		return !!output?.destination && output.key === s.key;
	}
	function protocol(s: HiddenSpeaker) {
		return s.kind === 'cast' ? 'Chromecast' : s.sonos ? 'Sonos' : 'UPnP / DLNA';
	}
	async function refresh() {
		const visit = ++revision;
		scanning = { cast: true, network: true, current: true };
		discoveryError = error = '';
		const failures: string[] = [];
		const current = player
			.outputState()
			.then((state) => {
				if (visit === revision) output = state;
			})
			.catch(() => {
				if (visit === revision) {
					output = undefined;
					failures.push(uiText('Current output unavailable.'));
				}
			})
			.finally(() => {
				if (visit === revision) scanning.current = false;
			});
		async function scan(kind: Speaker['kind']) {
			let found: Speaker[] = [];
			try {
				found = await scanSpeakers(kind);
			} catch {
				failures.push(
					uiText(
						kind === 'cast'
							? 'Chromecast discovery unavailable.'
							: 'Network speaker discovery unavailable.'
					)
				);
			}
			if (visit === revision) {
				scanning[kind] = false;
				speakers = [...speakers.filter((s) => s.kind !== kind), ...found].sort(
					(a, b) => a.name.localeCompare(b.name) || a.kind.localeCompare(b.kind)
				);
			}
		}
		await Promise.all([current, scan('cast'), scan('network')]);
		if (visit === revision) discoveryError = failures.join(' ');
	}
	function close() {
		open = false;
		revision++;
	}
	async function show() {
		if (ios) {
			choosing = true;
			error = '';
			try {
				await airplay.choose({
					current: uiText('Current output'),
					choose: uiText('Choose AirPlay output'),
					hint: uiText('Tap the AirPlay button below to see available speakers.')
				});
			} catch (e) {
				error = e instanceof Error ? e.message : uiText('The output is unavailable.');
				open = true;
			} finally {
				choosing = false;
			}
			return;
		}
		output = undefined;
		speakers = [];
		hidden = hiddenSpeakers();
		showHidden = advanced = choosing = false;
		open = true;
		void refresh();
	}
	async function route(to: () => ReturnType<typeof player.outputState>) {
		const visit = revision;
		choosing = true;
		error = '';
		try {
			const state = await to();
			if (visit === revision) output = state;
		} catch (e) {
			if (visit === revision)
				error = e instanceof Error ? e.message : uiText('The output is unavailable.');
		} finally {
			if (visit === revision) choosing = false;
		}
	}
	function hide(s: Speaker) {
		const { key, name, kind, sonos } = s;
		hidden = [...hidden.filter((h) => h.key !== key), { key, name, kind, sonos }];
		setHiddenSpeakers(hidden);
	}
	function restore(key: string) {
		hidden = hidden.filter((h) => h.key !== key);
		setHiddenSpeakers(hidden);
		if (!hidden.length) showHidden = false;
	}
	async function mirror() {
		try {
			await player.castScreen();
		} catch (e) {
			error = e instanceof Error ? e.message : uiText('The output is unavailable.');
		}
	}
</script>

{#if android || ios}
	<button
		class={settingsEntry ? 'settings-entry' : compact ? 'icon-button' : 'secondary'}
		class:player-control={compact}
		aria-label={uiText('Cast and audio output')}
		aria-haspopup="dialog"
		aria-expanded={open}
		disabled={ios && choosing}
		onclick={show}
	>
		{#if settingsEntry}<Cast size={19} /><span
				>{uiText('Cast and audio output')}{#if breadcrumb}<small class="breadcrumb"
						>{breadcrumb}</small
					>{/if}</span
			><ChevronRight size={16} />
		{:else}<PlayerActionFace
				{section}
				glyph={Cast}
				size={compact ? 21 : 18}
				label={uiText('Cast and audio output')}
				defaultLabel={!compact}
			/>{/if}
	</button>
{/if}
{#if open}
	<PlayerSheet title={uiText('Play on')} onclose={close} closeLabel={uiText('Close')}>
		{#snippet headerAction()}
			{#if android}
				<button
					class="tool"
					aria-label={uiText('Refresh speakers')}
					title={uiText('Refresh speakers')}
					disabled={searching || choosing}
					onclick={refresh}><RefreshCw size={20} /></button
				>
			{/if}
		{/snippet}
		{#if android}
			<ul class="speaker-list">
				<li class:current={output && !output.destination}>
					<button
						class="route"
						aria-pressed={!!output && !output.destination}
						disabled={choosing || scanning.current || !output}
						onclick={() => {
							if (output?.destination) void route(() => player.stopCasting());
						}}
					>
						<span class="symbol"><Smartphone size={20} /></span><span class="name"
							>{uiText('This device')}<small>Android</small></span
						>
						{#if output && !output.destination}<Check size={18} />{/if}
					</button>
				</li>
				{#if output?.destination && !visible.some(selected)}
					<li class="current">
						<div class="route">
							<span class="symbol"><SpeakerIcon size={20} /></span><span class="name"
								>{output.destination}<small>{uiText('Current output')}</small></span
							><Check size={18} />
						</div>
					</li>
				{/if}
				{#each visible as s (s.key)}
					<li class:current={selected(s)}>
						<button
							class="route"
							aria-pressed={selected(s)}
							disabled={choosing ||
								scanning.current ||
								scanning[s.kind] ||
								!output ||
								(!!output.destination && !selected(s))}
							onclick={() => {
								if (!selected(s))
									void route(() =>
										s.kind === 'cast'
											? player.googleCast({ id: s.id })
											: player.castTo({ id: s.id })
									);
							}}
						>
							<span class="symbol"
								>{#if s.kind === 'cast'}<Cast size={20} />{:else}<SpeakerIcon
										size={20}
									/>{/if}</span
							><span class="name">{s.name}<small>{protocol(s)}</small></span>
							{#if selected(s)}<Check size={18} />{/if}
						</button>
						{#if !selected(s)}<button
								class="tool"
								aria-label={uiText('Hide') + ' ' + s.name}
								disabled={choosing || !output}
								onclick={() => hide(s)}><EyeOff size={19} /></button
							>{/if}
					</li>
				{/each}
			</ul>
			{#if choosing || searching}<p class="hint" role="status">
					{uiText(choosing ? 'Connecting…' : 'Searching for speakers…')}
				</p>
			{:else if !visible.length && !output?.destination && !discoveryError}<p
					class="hint"
					role="status"
				>
					{uiText(hidden.length ? 'No visible speakers.' : 'No compatible receivers found.')}
				</p>{/if}
			{#if output?.destination}<p class="hint">
					{uiText('Choose This device to stop casting and pause playback.')}
				</p>{/if}
			{#if discoveryError}<p class="hint" role="status">{discoveryError}</p>{/if}
			{#if hidden.length}
				<button
					class="disclosure"
					aria-expanded={showHidden}
					onclick={() => (showHidden = !showHidden)}
					><EyeOff size={17} />{uiText('Hidden speakers')} ({hidden.length})</button
				>
				{#if showHidden}<ul class="speaker-list hidden">
						{#each hidden as s (s.key)}
							<li>
								<span class="name">{s.name}<small>{protocol(s)}</small></span><button
									class="tool"
									aria-label={uiText('Show') + ' ' + s.name}
									onclick={() => restore(s.key)}><Eye size={19} /></button
								>
							</li>
						{/each}
					</ul>{/if}
			{/if}
			{#if !output?.destination || speakers.some((s) => s.sonos)}
				<button
					class="disclosure"
					aria-controls={advanced ? extrasId : undefined}
					aria-expanded={advanced}
					onclick={() => (advanced = !advanced)}
					><Settings2 size={18} /><span>{uiText('More output options')}</span><ChevronRight
						size={16}
						class="arrow"
					/></button
				>
				{#if advanced}
					<div class="extras" id={extrasId}>
						{#if !output?.destination}
							<button
								class="output-option"
								disabled={choosing || searching || !output}
								onclick={() => route(() => player.googleCast())}
								><Cast size={19} /><span>{uiText('Choose Google Cast device')}</span><ChevronRight
									size={16}
								/></button
							>
							<button class="output-option" disabled={choosing} onclick={mirror}
								><Settings2 size={19} /><span>{uiText('Open Cast settings')}</span><ChevronRight
									size={16}
								/></button
							>
						{/if}
						{#if speakers.some((s) => s.sonos)}<SonosControls />{/if}
					</div>
				{/if}
			{/if}
		{/if}
		{#if error}<p role="alert">{error}</p>{/if}
	</PlayerSheet>
{/if}

<style>
	@supports (color: color-mix(in srgb, black, white)) {
		:global(dialog):has(.speaker-list) {
			--panel-fill: color-mix(in srgb, var(--surface) 96%, transparent);
		}
	}
	.breadcrumb,
	small,
	.hint {
		display: block;
		color: var(--muted);
		font-weight: 400;
	}
	.speaker-list {
		list-style: none;
		margin: 0;
		padding: 0;
	}
	.speaker-list li {
		display: flex;
		align-items: center;
		min-width: 0;
		border-radius: var(--radius);
	}
	.speaker-list .current {
		background: color-mix(in srgb, var(--accent) 15%, var(--surface));
	}
	.route,
	.tool,
	.output-option,
	.disclosure {
		color: inherit;
		background: transparent;
		border: 0;
		box-shadow: none;
	}
	.route {
		display: flex;
		flex: 1;
		min-width: 0;
		min-height: 54px;
		align-items: center;
		text-align: start;
		gap: 0.75rem;
		padding: 0.35rem 0.65rem;
	}
	.name {
		min-width: 0;
		flex: 1;
		overflow-wrap: anywhere;
		font-weight: 600;
	}
	small {
		font-size: 0.8rem;
	}
	.symbol {
		width: 2rem;
		height: 2rem;
		flex: none;
		border-radius: 50%;
		display: grid;
		place-items: center;
		color: var(--accent);
		background: color-mix(in srgb, var(--accent) 10%, transparent);
	}
	.tool {
		display: inline-grid;
		place-items: center;
		width: 44px;
		height: 44px;
		flex: none;
		padding: 0;
	}
	.disclosure,
	.output-option {
		display: flex;
		align-items: center;
		gap: 0.75rem;
		width: 100%;
		min-height: 48px;
		padding: 0.65rem 0.8rem;
		text-align: start;
	}
	.disclosure {
		color: var(--muted);
	}
	.disclosure span,
	.output-option span {
		flex: 1;
		overflow-wrap: anywhere;
	}
	.disclosure :global(svg),
	.output-option :global(svg) {
		flex: none;
	}
	.disclosure[aria-expanded='true'] :global(.arrow) {
		transform: rotate(90deg);
	}
	.output-option + .output-option {
		border-top: 1px solid var(--line);
	}
	.hint {
		font-size: 0.85rem;
		margin: 0.35rem 0.65rem;
	}
	.hidden {
		padding-inline-start: 0.65rem;
	}
	.extras {
		display: grid;
		min-width: 0;
		padding: 0 0.35rem 0.4rem;
		background: var(--surface);
		border-radius: var(--radius);
	}
</style>
