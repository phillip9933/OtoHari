<script lang="ts">
	import { uiText } from '../i18n';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import { onMount } from 'svelte';
	import type { Session } from '../connection';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { addRecording } from './recordingPlaylist';
	import type { PlayerTrack } from '../player';
	import { errorMessage } from './catalog';
	import { playlists, createPlaylist, addLocalTracks, type Playlist } from './playlists';
	import PlaylistDialog from './PlaylistDialog.svelte';
	import PlaylistNameForm from './PlaylistNameForm.svelte';
	let {
		session,
		tracks = [],
		recording,
		onclose
	}: {
		session: Session;
		tracks?: PlayerTrack[];
		recording?: components['schemas']['TrackIntake'];
		onclose: () => void;
	} = $props();
	const count = $derived(recording ? 1 : tracks.length);
	let items = $state<Playlist[]>([]),
		selected = $state(''),
		creating = $state(false);
	let loading = $state(true),
		busy = $state(false),
		error = $state(''),
		failed = $state(false),
		receipt = $state('');
	// Keep a listener's explicit choice local. A rename or cover edit on DN also
	// changes updated_at, so the server timestamp cannot tell us the last add.
	const recentKey = $derived(
		session.userId
			? 'otohari.playlist-destination.v1.' + JSON.stringify([session.serverUrl, session.userId])
			: null
	);
	function ordered(choices: Playlist[]) {
		const compare = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
		choices.sort((a, b) => compare.compare(a.name, b.name));
		try {
			const recent = recentKey && localStorage.getItem(recentKey);
			const index = choices.findIndex((item) => item.id === recent);
			if (index > 0) choices.unshift(...choices.splice(index, 1));
		} catch {
			// Storage is optional. Keep the alphabetical order.
		}
		return choices;
	}
	async function load() {
		loading = true;
		error = '';
		failed = false;
		try {
			items = ordered((await playlists(session)).filter((item) => item.can_edit));
			selected = items[0]?.id ?? '';
		} catch (cause) {
			error = errorMessage(cause);
			failed = true;
		} finally {
			loading = false;
		}
	}
	onMount(() => {
		void load();
	});
	async function create(name: string) {
		const item = await createPlaylist(session, name);
		items = ordered([item, ...items]);
		selected = item.id;
		creating = false;
		error = '';
	}
	async function add() {
		const target = items.find((item) => item.id === selected);
		if (busy || !target || !count) return;
		busy = true;
		error = '';
		try {
			const key = recentKey;
			const added = recording
				? await addRecording(session, target.id, recording)
				: await addLocalTracks(session, target.id, tracks);
			const n = added.tracks.length;
			if (key && n > 0) {
				try {
					localStorage.setItem(key, target.id);
				} catch {
					// DN has already accepted the tracks. Don't invite a duplicate retry.
				}
			}
			receipt = 'Added ' + n + (n === 1 ? ' track to ' : ' tracks to ') + target.name + '.';
		} catch (cause) {
			error = errorMessage(cause);
		} finally {
			busy = false;
		}
	}
</script>

<PlaylistDialog
	title={creating ? uiText('New playlist') : uiText('Add to playlist')}
	{onclose}
	{busy}
>
	{#if creating}
		<PlaylistNameForm
			action="Create playlist"
			onsubmit={create}
			oncancel={() => (creating = false)}
			bind:busy
		/>
	{:else if receipt}
		<p role="status">{receipt}</p>
		<button class="primary" onclick={onclose}>{uiText('Done')}</button>
	{:else}
		{#if loading}<p role="status">{uiText('Loading playlists…')}</p>
		{:else if failed}<p role="alert">{error}</p>
			<button class="secondary" onclick={load}>{uiText('Try again')}</button>
		{:else}
			{#if items.length}
				<label
					>{uiText('Playlist')}<InlineChoice {selected}
						><select bind:value={selected} disabled={busy}>
							{#each items as item (item.id)}<option value={item.id}>{item.name}</option>{/each}
						</select></InlineChoice
					></label
				>
			{:else}<p>{uiText('Create a playlist to save these tracks.')}</p>{/if}
			<button class="text-button" disabled={busy} onclick={() => (creating = true)}
				>{uiText('New playlist')}</button
			>
			{#if error}<p role="alert">{error}</p>{/if}
		{/if}
		<div class="actions">
			{#if selected && !failed && !loading}<button
					class="primary"
					disabled={busy || !count}
					onclick={add}
					>{uiText('Add')}
					{count === 1 ? uiText('track') : count + ' tracks'}</button
				>{/if}
			<button class="secondary" disabled={busy} onclick={onclose}>{uiText('Cancel')}</button>
		</div>
	{/if}
</PlaylistDialog>
