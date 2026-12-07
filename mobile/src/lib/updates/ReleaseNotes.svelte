<script lang="ts">
	import { uiFormat, uiText } from '../i18n';
	import { installedReleaseNotes } from './installedReleaseNotes';

	let {
		version,
		installed = false,
		notes = ''
	}: { version: string; installed?: boolean; notes?: string } = $props();
	let open = $state(false);
	let attempt = $state(0);
	let rendered = $state<Promise<string>>();

	async function read(source: Promise<string>) {
		const text = await source;
		if (!text.trim()) return '';
		const { renderNotes } = await import('./releaseMarkdown');
		return renderNotes(text);
	}

	$effect(() => {
		if (!open) return;
		void attempt;
		const controller = new AbortController();
		const timer = setTimeout(() => controller.abort(), 15000);
		rendered = read(
			installed ? installedReleaseNotes(version, controller.signal) : Promise.resolve(notes)
		).finally(() => clearTimeout(timer));
		return () => {
			clearTimeout(timer);
			controller.abort();
		};
	});
</script>

<details class="settings-disclosure" data-surface="panel" bind:open>
	<summary
		>{installed
			? uiFormat('Release notes for installed version {version}', { version })
			: uiFormat('Release notes for available update {version}', { version })}</summary
	>
	{#if open && rendered}
		{#await rendered}
			<p role="status">{uiText('Loading release notes…')}</p>
		{:then html}
			{#if html}
				<!-- eslint-disable-next-line svelte/no-at-html-tags -- The Markdown renderer escapes HTML, limits links to HTTPS, and suppresses images. -->
				<div class="notes" dir="auto">{@html html}</div>
			{:else}
				<p>{uiText('No release notes were published for this version.')}</p>
			{/if}
		{:catch}
			<p role="status">{uiText('Could not load release notes.')}</p>
			<button class="secondary" onclick={() => attempt++}>{uiText('Try again')}</button>
		{/await}
	{/if}
</details>

<style>
	.notes {
		line-height: 1.5;
		overflow-wrap: anywhere;
		overflow-x: auto;
	}
	.notes :global(:is(h1, h2, h3, h4, h5, h6)) {
		color: inherit;
		font-size: 1.05em;
		margin: 1em 0 0.35em;
	}
	.notes :global(:is(p, ul, ol, pre, blockquote)) {
		margin-block: 0.5em;
	}
	.notes :global(:is(ul, ol)) {
		padding-inline-start: 1.5em;
	}
	.notes :global(pre) {
		overflow-x: auto;
	}
	.notes :global(a) {
		text-decoration: underline;
	}
</style>
