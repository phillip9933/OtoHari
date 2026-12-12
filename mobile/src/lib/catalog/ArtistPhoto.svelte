<script lang="ts">
	import { ImagePlus, Pencil, RotateCcw } from '@lucide/svelte';
	import { onDestroy } from 'svelte';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { combineSignals } from '../abortSignals';
	import { getJson, type Session } from '../connection';
	import { tr, uiText } from '../i18n';
	import { limitedBlob } from '../limitedBlob';
	import PlayerSheet from '../player/PlayerSheet.svelte';
	import { artistArtwork } from './artistArtwork';
	import { path } from './catalog';
	import Cover from './Cover.svelte';
	import { coverFromFile, saveArtistPhoto } from './playlistCoverOverrides';

	let {
		session,
		name,
		mbid,
		localId,
		photoKey,
		photoOverride,
		cacheOnly,
		deviceArt,
		onclose
	}: {
		session: Session;
		name: string;
		mbid?: string | null;
		localId?: string | null;
		photoKey?: string;
		photoOverride?: string;
		cacheOnly: boolean;
		deviceArt?: string;
		onclose: () => void;
	} = $props();

	const picture = $derived(artistArtwork(mbid, localId, false, 640));
	let editing = $state(false);
	let busy = $state(false);
	let loading = $state(false);
	let error = $state('');
	let linkedPhoto = $state<string>();
	let input = $state<HTMLInputElement>();
	let photoRequest: AbortController | undefined;

	function commonsPhoto(value?: string | null) {
		if (!value) return;
		try {
			const url = new URL(value);
			if (
				url.hostname === 'upload.wikimedia.org' &&
				url.protocol === 'https:' &&
				!url.username &&
				!url.password &&
				!url.port
			)
				return url.href;
		} catch {
			// The server may supply missing or invalid image metadata.
		}
	}

	$effect(() => {
		const account = session;
		const id = mbid;
		linkedPhoto = undefined;
		loading = false;
		if (!editing || !id || cacheOnly) return;
		const request = new AbortController();
		loading = true;
		void getJson<components['schemas']['ArtistExtendedInfo']>(
			account,
			path('/api/v3/artists/{artist_mbid}/extended', { artist_mbid: id }),
			request.signal
		)
			.then(async (result) => {
				const url = commonsPhoto(result.image);
				if (!url || request.signal.aborted) return;
				const source = await download(url, request.signal);
				if (!request.signal.aborted) linkedPhoto = source;
			})
			.catch(() => {})
			.finally(() => {
				if (!request.signal.aborted) loading = false;
			});
		return () => request.abort();
	});

	onDestroy(() => photoRequest?.abort());

	function closeEditor() {
		photoRequest?.abort();
		editing = false;
	}

	async function apply(read?: (signal: AbortSignal) => Promise<string>) {
		if (!photoKey || busy) return;
		const account = session;
		const key = photoKey;
		const request = new AbortController();
		photoRequest = request;
		busy = true;
		error = '';
		try {
			const source = read ? await read(request.signal) : undefined;
			if (request.signal.aborted) return;
			await saveArtistPhoto(account, key, source);
			if (!request.signal.aborted) closeEditor();
		} catch (cause) {
			if (!request.signal.aborted)
				error = cause instanceof Error ? cause.message : uiText('Could not load image.');
		} finally {
			if (photoRequest === request) busy = false;
		}
	}

	async function download(url: string, signal: AbortSignal) {
		try {
			const response = await fetch(url, {
				signal: combineSignals(signal, AbortSignal.timeout(12000)),
				credentials: 'omit',
				referrerPolicy: 'no-referrer',
				redirect: 'error'
			});
			if (!response.ok) throw Error();
			const blob = await limitedBlob(response, 12 * 1024 * 1024);
			return await coverFromFile(new File([blob], 'portrait', { type: blob.type }), true);
		} catch {
			throw Error(tr('Could not download this photo.', 'この写真をダウンロードできませんでした。'));
		}
	}

	function upload(event: Event & { currentTarget: HTMLInputElement }) {
		const file = event.currentTarget.files?.[0];
		event.currentTarget.value = '';
		if (file) void apply(() => coverFromFile(file, true));
	}
</script>

<PlayerSheet
	title={name}
	closeLabel={tr('Close artist photo', 'アーティストの写真を閉じる')}
	{onclose}
	fullScreen
>
	<div class="photo">
		<Cover
			{session}
			path={cacheOnly ? deviceArt : picture.art}
			fallback={cacheOnly ? undefined : picture.fallbackArt}
			seed={photoKey || name}
			{cacheOnly}
			override={photoOverride}
			contain
		/>
	</div>
	{#snippet footer()}
		{#if photoKey}
			<button
				class="icon-button"
				aria-label={tr('Change artist photo', 'アーティストの写真を変更')}
				title={tr('Change artist photo', 'アーティストの写真を変更')}
				aria-haspopup="dialog"
				onclick={() => {
					error = '';
					editing = true;
				}}><Pencil size={19} /></button
			>
		{/if}
	{/snippet}
</PlayerSheet>

{#if editing}
	<PlayerSheet
		title={tr('Change artist photo', 'アーティストの写真を変更')}
		onclose={closeEditor}
		{busy}
	>
		<p class="location">
			{tr('Photo changes are saved on this device.', '写真の変更はこの端末に保存されます。')}
		</p>
		<div class="actions">
			<button class="primary" onclick={() => input?.click()} disabled={busy}>
				<ImagePlus size={18} />{tr('Upload a photo', '写真をアップロード')}
			</button>
			<input
				type="file"
				accept="image/jpeg,image/png,image/webp,image/gif,image/avif"
				bind:this={input}
				onchange={upload}
				hidden
			/>
			{#if photoOverride}
				<button class="secondary" onclick={() => apply()} disabled={busy}>
					<RotateCcw size={17} />{tr('Restore default photo', '既定の写真に戻す')}
				</button>
			{/if}
		</div>
		{#if error}<p role="alert">{error}</p>{/if}
		{#if busy}<p role="status">{tr('Saving photo…', '写真を保存中…')}</p>{/if}
		{#if mbid && !cacheOnly}
			<h3>{tr('Photos linked to this artist', 'このアーティストに関連付けられた写真')}</h3>
			{#if loading}
				<p role="status">{tr('Looking for photos…', '写真を検索中…')}</p>
			{:else if linkedPhoto}
				{@const source = linkedPhoto}
				<button
					class="secondary photo-choice"
					aria-label={tr('Use Wikimedia Commons photo', 'ウィキメディア・コモンズの写真を使用')}
					disabled={busy}
					onclick={() => apply(async () => source)}
				>
					<img src={source} alt="" />
					<span>Wikimedia Commons</span>
				</button>
			{:else}
				<p>{tr('No linked photos available.', '関連付けられた写真はありません。')}</p>
			{/if}
		{/if}
	</PlayerSheet>
{/if}

<style>
	.photo {
		flex: 1;
		min-height: 0;
		display: grid;
		place-items: center;
		overflow: hidden;
	}
	.photo :global(.cover) {
		width: 100%;
		height: 100%;
		min-height: 0;
		grid-template: minmax(0, 1fr) / minmax(0, 1fr);
		aspect-ratio: auto;
		background: transparent;
	}
	.location {
		color: var(--muted);
	}
	.actions {
		display: flex;
		flex-wrap: wrap;
		gap: 0.45rem;
	}
	.photo-choice {
		display: flex;
		justify-content: flex-start;
		padding: 0.35rem 0.65rem 0.35rem 0.35rem;
	}
	.photo-choice img {
		width: 3.5rem;
		aspect-ratio: 1;
		object-fit: cover;
		border-radius: var(--radius);
		background: var(--surface);
	}
</style>
