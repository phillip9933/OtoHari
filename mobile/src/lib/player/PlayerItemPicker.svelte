<script lang="ts">
	import {
		Album,
		AudioLines,
		AudioWaveform,
		Captions,
		Cast,
		Check,
		ChevronDown,
		CirclePlay,
		Clock,
		Disc3,
		Download,
		EllipsisVertical,
		Heart,
		Image,
		ListEnd,
		ListMusic,
		ListPlus,
		ListVideo,
		Music2,
		Pause,
		Play,
		Radio,
		Repeat,
		Search,
		Settings2,
		Shuffle,
		SkipBack,
		SkipForward,
		SlidersHorizontal,
		Star,
		TextCursor,
		Timer,
		Type,
		UserRound,
		Volume2
	} from '@lucide/svelte';
	import { available, type Section } from '../boards/layout';
	import { uiText } from '../i18n';
	import { isPlayerText } from './composition';

	let {
		items,
		choose,
		hasSpace
	}: {
		items: Section[];
		choose: (id: string) => void;
		hasSpace: boolean;
	} = $props();
	const placedDescription = $props.id();
	const categories = ['Playback', 'Display', 'Actions'] as const;
	type Category = (typeof categories)[number];
	let category = $state<Category>('Playback');
	let query = $state('');
	const catalog: Record<string, [Category, typeof Play]> = {
		play: ['Playback', Play],
		pause: ['Playback', Pause],
		toggle: ['Playback', CirclePlay],
		previous: ['Playback', SkipBack],
		next: ['Playback', SkipForward],
		shuffle: ['Playback', Shuffle],
		'track-radio': ['Playback', Radio],
		repeat: ['Playback', Repeat],
		seek: ['Playback', SlidersHorizontal],
		volume: ['Playback', Volume2],
		timeline: ['Playback', AudioLines],
		transport: ['Playback', SkipForward],
		modes: ['Playback', Repeat],
		artwork: ['Display', Image],
		title: ['Display', Music2],
		artist: ['Display', UserRound],
		album: ['Display', Album],
		text: ['Display', TextCursor],
		heading: ['Display', Type],
		elapsed: ['Display', Clock],
		remaining: ['Display', Timer],
		duration: ['Display', Clock],
		'queue-panel': ['Display', ListVideo],
		'up-next': ['Display', ListEnd],
		favorite: ['Actions', Heart],
		rating: ['Actions', Star],
		quality: ['Actions', Disc3],
		lyrics: ['Actions', Captions],
		levels: ['Actions', AudioWaveform],
		sleep: ['Actions', Timer],
		output: ['Actions', Cast],
		queue: ['Actions', ListMusic],
		playlist: ['Actions', ListPlus],
		download: ['Actions', Download],
		more: ['Actions', EllipsisVertical],
		close: ['Actions', ChevronDown],
		settings: ['Actions', Settings2]
	};
	const options = new Map(available('player').map(({ id, label }) => [id, label]));
	const fields = Object.entries(catalog).flatMap(([name, [category, icon]]) => {
		const id = 'player-' + name;
		const label = options.get(id);
		return label ? [{ id, label, category, icon }] : [];
	});
	const search = $derived(query.trim().toLocaleLowerCase());
	const results = $derived(
		fields.filter((field) =>
			search
				? uiText(field.label).toLocaleLowerCase().includes(search)
				: field.category === category
		)
	);
</script>

<div class="picker">
	<span hidden id={placedDescription}>{uiText('On grid')}</span>
	<label class="search"
		><Search size={17} aria-hidden="true" /><input
			type="search"
			aria-label={uiText('Find a feature')}
			placeholder={uiText('Find a feature')}
			bind:value={query}
		/></label
	>
	<div class="categories" role="group" aria-label={uiText('Add item')}>
		{#each categories as name (name)}
			<button
				aria-pressed={!search && name === category}
				onclick={() => {
					category = name;
					query = '';
				}}>{uiText(name)}</button
			>
		{/each}
	</div>
	<div class="results">
		{#each results as option (option.id)}
			{@const placed = !isPlayerText(option.id) && items.some((item) => item.id === option.id)}
			<button
				class="tile"
				disabled={!hasSpace && !placed}
				aria-describedby={placed ? placedDescription : undefined}
				onclick={() => choose(option.id)}
			>
				<option.icon size={21} aria-hidden="true" />
				<span>{uiText(option.label)}</span>
				{#if placed}<Check class="placed" size={13} aria-hidden="true" />{/if}
			</button>
		{:else}<p>{uiText('No matching features.')}</p>{/each}
	</div>
</div>

<style>
	.picker {
		display: grid;
		gap: 0.8rem;
	}
	.search {
		display: flex;
		align-items: center;
		gap: 0.6rem;
		background: var(--surface);
		border: 1px solid var(--line);
		border-radius: var(--radius);
		padding-inline: 0.65rem;
	}
	.search input {
		background: transparent;
		border: 0;
		box-shadow: none;
		flex: 1;
		min-width: 0;
		padding-inline: 0;
	}
	.categories {
		display: flex;
		gap: 0.25rem;
		padding: 0.2rem;
		background: var(--surface);
		border-radius: var(--radius);
	}
	.categories button {
		flex: 1;
		padding: 0.35rem 0.2rem;
		min-height: 2.5rem;
		box-shadow: none;
		border: 0;
		background: transparent;
	}
	.categories button[aria-pressed='true'] {
		color: var(--dn-action-content);
		background: var(--dn-action);
	}
	.results {
		display: grid;
		gap: 0.4rem;
		grid-template-columns: repeat(auto-fit, minmax(min(100%, 6.2rem), 1fr));
	}
	.tile {
		position: relative;
		display: flex;
		flex-direction: column;
		justify-content: center;
		align-items: center;
		gap: 0.35rem;
		min-height: 4.8rem;
		font-size: 0.82rem;
		line-height: 1.2;
		padding: 0.55rem 0.3rem;
	}
	.tile :global(.placed) {
		position: absolute;
		inset-block-start: 0.4rem;
		inset-inline-end: 0.4rem;
		color: var(--accent);
	}
</style>
