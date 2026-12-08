<script lang="ts">
	import { uiText } from '../i18n';
	import { onDestroy, type Snippet } from 'svelte';
	import { saveOfflineTracks, offlineSupported, offlineInventory } from '../offline/media';
	import {
		CloudDownload,
		Ellipsis,
		EllipsisVertical,
		Heart,
		ListEnd,
		ListPlus,
		ListStart,
		ListVideo,
		Radio,
		X
	} from '@lucide/svelte';
	import {
		player,
		placementMessage,
		supportsUpNext,
		type PlayerTrack,
		type QueuePlacement
	} from '../player';
	import { tr } from '../i18n';
	import type { Session } from '../connection';
	import { errorMessage } from './catalog';
	import AddToPlaylist from './AddToPlaylist.svelte';
	import PlaylistDialog from './PlaylistDialog.svelte';
	import Favorite from './Favorite.svelte';
	import PlayerSheet from '../player/PlayerSheet.svelte';
	import HomePinButton from './HomePinButton.svelte';
	import { trackPin } from './homePins';
	import SoundMix from '../player/SoundMix.svelte';
	import { canSeedSoundMix } from './soundMix';
	import TrackTools from '../player/TrackTools.svelte';
	let {
		session,
		tracks,
		label,
		vertical = false,
		albumActions = false,
		localOnly = false,
		deviceAvailable,
		collection,
		favorite
	}: {
		session: Session;
		tracks: PlayerTrack[];
		label: string;
		vertical?: boolean;
		albumActions?: boolean;
		collection?: Snippet<[() => void]>;
		localOnly?: boolean;
		deviceAvailable?: boolean;
		favorite?: boolean;
	} = $props();
	let menu = $state<'actions' | 'playlist' | 'mix' | null>(null),
		busy = $state(false),
		error = $state(''),
		message = $state(''),
		saved = $state<boolean>();
	let onDevice = $state(false);
	$effect(() => {
		const current = session,
			id = !collection && tracks.length === 1 ? tracks[0].id : undefined;
		let live = true;
		onDevice = deviceAvailable ?? localOnly;
		if (
			deviceAvailable === undefined &&
			menu === 'actions' &&
			!localOnly &&
			id &&
			offlineSupported &&
			current.userId
		)
			void offlineInventory(current)
				.then((data) => {
					if (live) onDevice = data.byId.has(id);
				})
				.catch(() => {});
		return () => {
			live = false;
		};
	});
	let downloadRequest = $state<AbortController>();
	onDestroy(() => downloadRequest?.abort());
	export function downloadFromAlbum(albumTracks: PlayerTrack[]) {
		if (busy || !albumTracks.length) return;
		menu = 'actions';
		void download(albumTracks);
	}
	async function download(batch = tracks) {
		busy = true;
		error = '';
		const request = new AbortController();
		downloadRequest = request;
		message = 'Saving offline…';
		try {
			const result = await saveOfflineTracks(
				session,
				batch,
				(done, total) => {
					if (!request.signal.aborted) message = 'Saving offline · ' + done + ' of ' + total;
				},
				request.signal
			);
			if (!request.signal.aborted) {
				if (result.failed) {
					error = result.message;
					message = '';
				} else message = result.message;
			}
		} catch (e) {
			if (!request.signal.aborted) {
				error = errorMessage(e);
				message = '';
			}
		} finally {
			downloadRequest = undefined;
			busy = false;
		}
	}
	async function enqueue(placement: QueuePlacement) {
		busy = true;
		error = '';
		try {
			await player.enqueue(tracks, session, placement);
			menu = null;
			message = placementMessage(placement);
		} catch (e) {
			error = errorMessage(e);
		} finally {
			busy = false;
		}
	}
</script>

<button
	class:icon-button={!vertical}
	class:bare-dots={vertical}
	aria-label={label}
	aria-haspopup="dialog"
	title={label}
	onclick={() => {
		menu = 'actions';
		message = error = '';
	}}
	>{#if vertical}<EllipsisVertical size={18} />{:else}<Ellipsis size={18} />{/if}</button
>
{#if !menu}<span class="sr-only" role="status">{message}</span>{/if}
{#snippet favoriteAction(active: boolean)}
	<Heart size={18} fill={active ? 'currentColor' : 'none'} aria-hidden="true" />
	{uiText(active ? 'Remove from favorites' : 'Add to favorites')}
{/snippet}
{#snippet actionIcon(Icon: typeof Radio)}
	{#if albumActions}<Icon size={18} aria-hidden="true" />{/if}
{/snippet}
{#snippet actions()}
	<div class="choices" class:album-choices={albumActions}>
		{#if !busy}{@render collection?.(() => (menu = null))}{/if}
		{#if !collection && tracks.length === 1}<HomePinButton
				{session}
				pin={trackPin(tracks[0])}
				compact
				ondone={() => (menu = null)}
			/>{/if}
		{#if !localOnly && !collection && tracks.length === 1 && canSeedSoundMix(tracks[0])}
			<button disabled={busy} onclick={() => (menu = 'mix')}
				>{@render actionIcon(Radio)}{uiText('Track Radio')}</button
			>
		{/if}
		{#if tracks.length}<button disabled={busy} onclick={() => enqueue('next')}
				>{@render actionIcon(ListStart)}{uiText('Play next')}</button
			>
			{#if supportsUpNext}<button disabled={busy} onclick={() => enqueue('upNext')}
					>{@render actionIcon(ListVideo)}{tr('Add to Up Next', '次の再生リストに追加')}</button
				>{/if}
			<button disabled={busy} onclick={() => enqueue('end')}
				>{@render actionIcon(ListEnd)}{uiText('Add to queue')}</button
			>
			{#if !localOnly}<button disabled={busy} onclick={() => (menu = 'playlist')}
					>{@render actionIcon(ListPlus)}{uiText('Add to playlist')}</button
				>{/if}
			{#if offlineSupported && !localOnly}<button disabled={busy} onclick={() => download()}
					>{@render actionIcon(CloudDownload)}{uiText('Save offline')}</button
				>{/if}
			{#if !collection && onDevice && tracks.length === 1}
				<TrackTools
					{session}
					track={tracks[0]}
					mode="field"
					title={uiText('Track preferences')}
					startOpen={true}
					fields={['player-favorite', 'player-rating']}
				/>
			{:else if !collection && !localOnly && favorite !== undefined && tracks.length === 1}<Favorite
					{session}
					kind="track"
					id={tracks[0].id}
					value={saved ?? favorite}
					onchange={(v) => (saved = v)}
					face={albumActions ? favoriteAction : undefined}
				/>{/if}{/if}
		{#if downloadRequest}<button
				onclick={() => {
					downloadRequest?.abort();
					menu = null;
					message = '';
				}}>{@render actionIcon(X)}{uiText('Cancel saving')}</button
			>
		{:else if !albumActions}<button disabled={busy} onclick={() => (menu = null)}
				>{uiText('Close')}</button
			>{/if}
	</div>
	{#if error}<p role="alert">{error}</p>{:else if message}<p role="status">{message}</p>{/if}
{/snippet}
{#snippet closeFooter()}
	<button class="secondary" disabled={busy} onclick={() => (menu = null)}>{uiText('Close')}</button>
{/snippet}
{#if menu === 'actions'}
	{#if collection}
		<PlayerSheet
			title={label}
			onclose={() => (menu = null)}
			closeInFooter={albumActions}
			closeLabel={albumActions ? uiText('Close') : undefined}
			{busy}
		>
			{@render actions()}
		</PlayerSheet>
	{:else}
		<PlaylistDialog
			title={tracks.length === 1 ? tracks[0].title : label}
			dismissOnBackdrop={albumActions}
			footer={albumActions ? closeFooter : undefined}
			onclose={() => (menu = null)}
			{busy}
		>
			{@render actions()}
		</PlaylistDialog>
	{/if}
{:else if menu === 'mix'}
	<PlayerSheet title={uiText('Track Radio')} onclose={() => (menu = null)}>
		<SoundMix {session} track={tracks[0]} ondone={() => (menu = null)} />
	</PlayerSheet>
{:else if menu === 'playlist'}<AddToPlaylist
		{tracks}
		{session}
		onclose={() => (menu = null)}
	/>{/if}

<style>
	.bare-dots {
		display: grid;
		place-items: center;
		width: 44px;
		height: 44px;
		padding: 0;
		background: transparent;
		border: 0;
		color: var(--muted);
	}
	.choices {
		display: grid;
		gap: 0.3rem;
	}
	.choices button,
	.choices :global(.plain),
	.choices :global(.secondary),
	.choices :global(.text-button) {
		width: 100%;
		justify-content: flex-start;
		min-height: 44px;
		text-align: left;
	}
	.album-choices > :is(button, :global(a)) {
		display: flex;
		align-items: center;
		justify-content: flex-start;
		gap: 0.65rem;
		margin: 0;
		padding: 0.4rem 0.3rem;
		border: 0;
		border-radius: var(--radius);
		background: transparent;
		box-shadow: none;
		font-weight: 500;
	}
	.album-choices > :global(a svg) {
		order: -1;
	}
	.album-choices > :global(button svg),
	.album-choices > :global(a svg) {
		flex: none;
		width: 18px;
		height: 18px;
	}
</style>
