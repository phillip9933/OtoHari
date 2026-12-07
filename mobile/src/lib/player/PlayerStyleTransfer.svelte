<script lang="ts">
	import { readLayoutQr } from './layoutQr';
	import LayoutQr from './LayoutQr.svelte';
	import { uiText } from '../i18n';
	import { sectionTitle, type Section } from '../boards/layout';
	import { readLayoutFile, saveLayoutFile } from './layoutFiles';
	import { isPlayerGrid, GRID_COLUMNS, GRID_ROWS } from './grid';
	import { playerCanvas } from './composition';
	import { exportPlayerStyle, importPlayerStyle } from './playerStyle';
	let {
		sections,
		mode,
		savedKey,
		onload
	}: {
		sections: Section[];
		mode: 'export' | 'import' | 'share';
		savedKey?: string;
		onload: (sections: Section[]) => void;
	} = $props();
	let input = $state(''),
		review = $state<Section[] | null>(null),
		error = $state(''),
		notice = $state('');
	let output = $state<HTMLTextAreaElement>();
	let chooser = $state<HTMLInputElement>();
	let saving = $state(false);
	let operation = 0;
	const exported = $derived.by(() => {
		if (mode === 'import') return { text: '', error: '' };
		try {
			const source = savedKey ? importPlayerStyle(localStorage.getItem(savedKey) ?? '') : sections;
			return { text: exportPlayerStyle(source), error: '' };
		} catch (cause) {
			return {
				text: '',
				error: cause instanceof Error ? cause.message : 'Could not export the layout.'
			};
		}
	});
	function select() {
		if (!output) return;
		error = '';
		output.focus();
		output.select();
		output.setSelectionRange(0, output.value.length);
		notice = 'Layout text selected.';
	}
	async function copy() {
		error = '';
		try {
			await navigator.clipboard.writeText(exported.text);
			if (mode === 'export') notice = 'Layout copied.';
		} catch {
			if (!output || mode !== 'export') return;
			select();
			notice = 'Layout text selected. Use your device’s Copy command.';
		}
	}
	function update(text: string) {
		operation++;
		input = text;
		review = null;
		error = notice = '';
	}
	function preview() {
		error = notice = '';
		try {
			review = importPlayerStyle(input);
		} catch (cause) {
			review = null;
			error = cause instanceof Error ? cause.message : 'Could not read the layout.';
		}
	}
	async function saveFile() {
		if (saving) return;
		const ticket = ++operation;
		saving = true;
		error = notice = '';
		try {
			const result = await saveLayoutFile(exported.text);
			if (ticket === operation)
				notice =
					result === 'saved'
						? 'Layout file saved.'
						: result === 'download'
							? 'Layout download started.'
							: 'Save cancelled.';
		} catch (cause) {
			if (ticket === operation)
				error = cause instanceof Error ? cause.message : 'Could not save the layout file.';
		} finally {
			saving = false;
		}
	}
	async function chooseFile(inputElement: HTMLInputElement) {
		const file = inputElement.files?.[0];
		inputElement.value = '';
		if (file) await reviewFile(file, readLayoutFile);
	}
	async function reviewFile(file: File, read: (file: File) => Promise<string>) {
		update('');
		const ticket = operation;
		try {
			const text = await read(file);
			if (ticket !== operation) return;
			input = text;
			preview();
		} catch (cause) {
			if (ticket === operation)
				error = cause instanceof Error ? cause.message : 'Could not open the layout file.';
		}
	}
	function load() {
		if (review === null) return;
		onload(review);
		review = null;
		input = '';
	}
</script>

<div data-part="player-layout-sharing">
	{#if mode === 'share'}
		{#if exported.error}<p role="alert">{exported.error}</p>{:else}<LayoutQr text={exported.text} />{/if}
	{:else if mode === 'export'}
		{#if exported.error}<p role="alert">{exported.error}</p>{:else}<label
				>{uiText('Layout JSON')}<textarea
					bind:this={output}
					rows="5"
					readonly
					spellcheck="false"
					value={exported.text}
				></textarea></label
			>
			<div class="settings-actions">
				<button type="button" class="secondary" disabled={saving} onclick={saveFile}
					>{uiText('Save layout file')}</button
				>
				<button type="button" class="secondary" onclick={copy}>{uiText('Copy layout')}</button
				><button type="button" class="text-button" onclick={select}>{uiText('Select text')}</button>
			</div>{/if}
	{:else}
		<LayoutQr onimport={(file) => reviewFile(file, readLayoutQr)} />
		<input
			hidden
			bind:this={chooser}
			type="file"
			accept=".json,application/json"
			aria-label={uiText('Layout JSON file')}
			onchange={(e) => chooseFile(e.currentTarget)}
		/>
		<button type="button" class="secondary" onclick={() => chooser?.click()}
			>{uiText('Choose layout file')}</button
		>
		<label
			>{uiText('Shared layout JSON')}<textarea
				rows="5"
				spellcheck="false"
				value={input}
				oninput={(e) => update(e.currentTarget.value)}
			></textarea></label
		><button type="button" class="secondary" disabled={!input.trim()} onclick={preview}
			>{uiText('Review imported layout')}</button
		>
		{#if review !== null}{@const hasHeader = review.some((s) => s.placement)}{@const canvas =
				playerCanvas(review)}{@const rows = hasHeader ? canvas : canvas.slice(1)}{@const count =
				rows.flat().length}
			<div class="review">
				{#if isPlayerGrid(review)}
					<p>
						{GRID_COLUMNS} × {GRID_ROWS} · {review.length}
						{uiText(review.length === 1 ? 'element' : 'elements')}
					</p>
					<ol>
						{#each [...review].sort((a, b) => a.grid!.y - b.grid!.y || a.grid!.x - b.grid!.x) as tile (tile.id)}
							<li>
								{sectionTitle(tile)} · {uiText('Column')}
								{tile.grid!.x + 1}, {uiText('Row')}
								{tile.grid!.y + 1} · {tile.grid!.w} × {tile.grid!.h}
							</li>
						{/each}
					</ol>
				{:else}<p>
						{rows.length}
						{rows.length === 1 ? uiText('row') : uiText('rows')} · {count}
						{count === 1 ? uiText('element') : uiText('elements')}
					</p>
					{#if rows.length}<ol>
							{#each rows as row, i (row[0].id)}<li>
									{#if i === 0 && hasHeader}<strong>{uiText('Header')}</strong> ·
									{/if}{row.map(sectionTitle).join(' · ')}
								</li>{/each}
						</ol>{:else}<p>{uiText('This layout has no player elements.')}</p>{/if}{/if}<button
					type="button"
					class="secondary"
					onclick={load}>{uiText('Load into editor')}</button
				>
			</div>{/if}
	{/if}{#if error}<p role="alert">{error}</p>{/if}{#if notice}<p role="status">
			{notice}
		</p>{/if}
</div>

<style>
	label {
		display: grid;
		gap: 0.25rem;
		margin-block: 0.5rem;
	}
	textarea {
		width: 100%;
		font-family: ui-monospace, monospace;
		resize: vertical;
	}
	.review {
		margin-block: var(--gap);
		overflow-wrap: anywhere;
	}
	.review p,
	.review ol {
		margin-block: 0.35rem;
	}
</style>
