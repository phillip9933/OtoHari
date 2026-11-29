<script lang="ts">
	import type { Session } from '../connection';
	import { uiText } from '../i18n';
	import { errorMessage } from './catalog';
	import type { DiscoverArtistRef } from './discovery';
	import { findStatedArtist } from './weeklyDiscover';
	let {
		session,
		active,
		saving,
		onadd
	}: {
		session: Session;
		active: boolean;
		saving: boolean;
		onadd: (artist: DiscoverArtistRef) => Promise<boolean>;
	} = $props();
	let query = $state(''),
		artists = $state.raw<DiscoverArtistRef[]>([]),
		error = $state(''),
		finished = $state(false);
	$effect(() => {
		const account = session,
			term = query.trim();
		artists = [];
		error = '';
		finished = false;
		if (!active || term.length < 2) return;
		const controller = new AbortController();
		const timer = setTimeout(async () => {
			try {
				const rows = await findStatedArtist(account, term, controller.signal);
				if (!controller.signal.aborted) {
					artists = rows;
					finished = true;
				}
			} catch (cause) {
				if (!controller.signal.aborted) error = errorMessage(cause);
			}
		}, 300);
		return () => {
			clearTimeout(timer);
			controller.abort();
		};
	});
</script>

<details>
	<summary>{uiText('Add to artists you love')}</summary>
	<label>{uiText('Find an artist')}<input type="search" bind:value={query} /></label>
	{#each artists as artist (artist.id)}
		<button
			class="text-button"
			disabled={saving}
			onclick={async () => {
				if (await onadd(artist)) query = '';
			}}
		>
			{uiText('Add')} · {artist.name}
		</button>
	{/each}
	{#if error}<p role="alert">{error}</p>{:else if finished && !artists.length}<p class="muted">
			{uiText('No matching artists.')}
		</p>{/if}
</details>

<style>
	summary {
		cursor: pointer;
		color: var(--accent);
		padding: 0.5rem 0;
	}
	label {
		display: grid;
		gap: 0.3rem;
	}
</style>
