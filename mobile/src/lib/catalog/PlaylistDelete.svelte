<script lang="ts" module>
	import type { Playlist } from './playlists';
	import type { SmartPlaylist } from './smartPlaylists';
	import type { DnSmartPlaylist } from './dnSmartPlaylists';

	export type DeleteTarget =
		| { kind: 'playlist'; value: Playlist }
		| { kind: 'dn'; value: DnSmartPlaylist }
		| { kind: 'device'; value: SmartPlaylist };
</script>

<script lang="ts">
	import type { Session } from '../connection';
	import { tr, uiText } from '../i18n';
	import { errorMessage } from './catalog';
	import { deletePlaylist } from './playlists';
	import { deleteDnSmartPlaylist } from './dnSmartPlaylists';
	import { writeSmartPlaylist } from './smartPlaylists';
	import PlaylistDialog from './PlaylistDialog.svelte';

	let { session, target, offline = false, onclose, ondeleted }: {
		session: Session;
		target: DeleteTarget;
		offline?: boolean;
		onclose: () => void;
		ondeleted: () => void;
	} = $props();
	let busy = $state(false);
	let error = $state('');
	const unavailable = $derived(offline && target.kind !== 'device');

	async function confirmDelete() {
		if (busy || unavailable) return;
		busy = true;
		error = '';
		try {
			if (target.kind === 'device') await writeSmartPlaylist(session, null, target.value);
			else if (target.kind === 'dn') await deleteDnSmartPlaylist(session, target.value);
			else await deletePlaylist(session, target.value);
			if (target.kind !== 'dn') window.dispatchEvent(new Event('dn-playlists-updated'));
			ondeleted();
		} catch (cause) {
			error = errorMessage(cause);
		} finally {
			busy = false;
		}
	}
</script>

<PlaylistDialog title={tr('Delete playlist?', 'プレイリストを削除しますか？')} {onclose} {busy} dismissOnBackdrop>
	<p>
		{uiText('Delete “')}{target.value.name}{uiText(target.kind === 'device' ? '” from this device?' : '” from DroppedNeedle?')}
		{#if target.kind === 'playlist'}
			{tr('Everyone with access will lose this playlist.', 'このプレイリストは全員が利用できなくなります。')}
		{/if}
		{tr('Songs stay in your library.', '曲はライブラリに残ります。')}
	</p>
	{#if unavailable}<p role="alert">{tr('Connect to DroppedNeedle to delete this playlist.', '削除するにはDroppedNeedleに接続してください。')}</p>
	{:else if error}<p role="alert">{error}</p>{/if}
	<div class="actions">
		<button class="secondary" disabled={busy} onclick={onclose}>{uiText('Cancel')}</button>
		<button class="primary" disabled={busy || unavailable} onclick={confirmDelete}>{uiText('Delete playlist')}</button>
	</div>
</PlaylistDialog>

<style>
	.actions {
		display: flex;
		flex-wrap: wrap;
		justify-content: flex-end;
		gap: 0.65rem;
	}
</style>
