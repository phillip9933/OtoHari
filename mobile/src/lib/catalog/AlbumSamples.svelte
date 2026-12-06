<script lang="ts">
	import { uiText } from '../i18n';
	import type { Session } from '../connection';
	import { errorMessage, type Album } from './catalog';
	import { albumSamples } from './sampleUrls';
	import CatalogSample from './CatalogSample.svelte';
	let { session, album, active }: { session: Session; album: Album; active: boolean } = $props();
	let clips = $state<Awaited<ReturnType<typeof albumSamples>> | undefined>(),
		error = $state(''),
		retry = $state(0);
	$effect(() => {
		if (!active) return;
		const controller = new AbortController();
		void retry;
		error = '';
		clips = undefined;
		void albumSamples(session, album, controller.signal, 8).then(
			(rows) => {
				if (!controller.signal.aborted) clips = rows;
			},
			(cause) => {
				if (!controller.signal.aborted) error = errorMessage(cause);
			}
		);
		return () => controller.abort();
	});
</script>

<section aria-label={uiText('Track previews')}>
	<h2>{uiText('Track previews')}</h2>
	{#if error}<p role="status">{error}</p>
		<button class="secondary" onclick={() => retry++}>{uiText('Try again')}</button>
	{:else if !clips}<p role="status">{uiText('Loading track previews…')}</p>
	{:else if !clips.length}<p>{uiText('No samples available for this album.')}</p>
	{:else}
		{#each clips as clip, index (clip)}
			<div class="row">
				<small>{clip.position || index + 1}</small><span>{clip.title}</span>
				<CatalogSample
					{session}
					{active}
					compact
					song={{ title: clip.title, artist: clip.artist_name || album.artist }}
					clipUrl={clip.preview_url}
				/>
			</div>
		{/each}
	{/if}
</section>

<style>
	.row {
		display: flex;
		align-items: center;
		gap: 0.75rem;
		padding: 0.3rem 0;
		border-bottom: 1px solid var(--line);
	}
	.row span {
		flex: 1;
		min-width: 0;
		overflow-wrap: anywhere;
	}
	small {
		color: var(--muted);
	}
</style>
