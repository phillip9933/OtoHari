<script lang="ts">
	import { tr, uiText } from '../i18n';
	import DetailText from './DetailText.svelte';
	let { title, details, genres }: { title: string; details?: string; genres: string[] } = $props();
</script>

{#if details}
	<section>
		<h2>{tr('About this album', 'アルバムについて')}</h2>
		<DetailText title={tr('About this album', 'アルバムについて')} context={title} text={details} />
	</section>
{/if}
{#if genres.length}
	<section>
		<h2>{uiText('Genres')}</h2>
		<ul class="album-genres">
			{#each genres as genre (genre)}<li>{genre}</li>{/each}
		</ul>
	</section>
{/if}

<style>
	section {
		margin-block: 1.2rem 0.4rem;
		padding-top: 0.65rem;
		border-top: 1px solid var(--line);
	}
	.album-genres {
		display: flex;
		flex-wrap: wrap;
		gap: 0.35rem;
		list-style: none;
		padding: 0;
	}
	.album-genres li {
		padding: 0.2rem 0.65rem;
		border: 1px solid var(--line);
		border-radius: 1rem;
		color: var(--muted);
		overflow-wrap: anywhere;
	}
</style>
