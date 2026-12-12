<script module lang="ts">
	let latestRequest: symbol | undefined;
</script>

<script lang="ts">
	import { Headphones } from '@lucide/svelte';
	import PlayerSheet from '../player/PlayerSheet.svelte';
	import SampleTransport from './SampleTransport.svelte';
	import { safePreview, albumSamples, readProviderSample } from './sampleUrls';
	import { tick } from 'svelte';
	import { apiAddress, DnError, getJson, type Session } from '../connection';
	import { readSmallResponse } from '../readSmallResponse';
	import { tr } from '../i18n';
	import { path, errorMessage } from './catalog';
	import { reportPick } from './discoverInteractions';
	import type { DeckCard } from './discoveryWidgets';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';

	let {
		session,
		card,
		song,
		album,
		clipUrl,
		compact = false,
		active,
		library = true
	}: {
		session: Session;
		card?: DeckCard;
		album?: { title: string; artist: string };
		clipUrl?: string;
		compact?: boolean;
		song?: { title: string; artist: string };
		active: boolean;
		library?: boolean;
	} = $props();
	let src = $state(''),
		title = $state(''),
		busy = $state(false),
		error = $state('');
	let audio = $state<HTMLAudioElement>();
	let opened = $state(false);
	const action = $derived(
		song
			? tr('Preview track', '曲を試聴')
			: compact
				? tr('Preview album', 'アルバムを試聴')
				: tr('Preview', '試聴')
	);
	let reported = false;
	let request: symbol | undefined;
	let controller: AbortController | undefined;
	const missing = () =>
		tr('No sample available for this selection.', 'この項目の試聴は利用できません。');
	function stopSample() {
		controller?.abort();
		if (latestRequest === request) latestRequest = undefined;
		audio?.pause();
	}
	$effect(() => {
		if (!active) {
			stopSample();
			opened = false;
		}
	});
	const previewKey = $derived(
		JSON.stringify([
			session.serverUrl, session.userId, card?.album.localId, card?.album.group,
			card?.album.artist, card?.album.title,
			song?.artist, song?.title, album?.artist, album?.title, clipUrl, library
		])
	);
	$effect(() => {
		void session.token;
		void previewKey;
		return () => {
			stopSample();
			if (src.startsWith('blob:')) URL.revokeObjectURL(src);
			src = title = error = '';
			busy = opened = reported = false;
		};
	});
	async function providerSample(signal: AbortSignal) {
		const target = song ?? album ?? card?.album;
		if (!target?.artist || !target.title) return;
		let clip;
		if (clipUrl && safePreview(clipUrl)) {
			clip = { title: target.title, url: clipUrl };
		} else if (song) {
			const result = await getJson<components['schemas']['TrackPreviewResponse']>(
				session,
				path('/api/v3/discover/track-preview', {}, { artist: target.artist, track: target.title }),
				signal
			);
			clip = { title: result.title ?? target.title, url: result.preview_url };
		} else {
			const [track] = await albumSamples(session, target, signal);
			if (track) clip = { title: track.title, url: track.preview_url };
		}
		if (!clip || !safePreview(clip.url)) return;
		const blob = await readProviderSample(clip.url, signal);
		signal.throwIfAborted();
		title = clip.title;
		src = URL.createObjectURL(blob);
		await tick();
		if (request === latestRequest && active && !document.hidden && !signal.aborted) {
			// A WebView can require another tap after the asynchronous lookup.
			await audio?.play().catch(() => {});
		}
	}
	async function localSample(id: string, signal: AbortSignal) {
		const page = await getJson<components['schemas']['TrackPage']>(
			session,
			path('/api/v3/library/albums/match/{mbid}', { mbid: id }, { limit: 1, offset: 0 }),
			signal
		);
		const track = page.items[0];
		if (!track?.id) return;
		const url = apiAddress(
			session.serverUrl,
			path('/api/v3/stream/{source}/{*key}', { source: 'local', '*key': track.id })
		);
		const result = await readSmallResponse(
			session.serverUrl,
			url,
			session.token,
			'preview',
			signal
		);
		if (result.status !== 206 || !result.data) return;
		signal.throwIfAborted();
		const clip = new Blob([Uint8Array.from(atob(result.data), (c) => c.charCodeAt(0))], {
			type: result.type
		});
		src = URL.createObjectURL(clip);
		title = track.title;
	}
	async function findSample() {
		if (busy) return;
		busy = true;
		error = '';
		controller = new AbortController();
		const signal = controller.signal;
		request = latestRequest = Symbol();
		const id = card?.album.localId || card?.album.group;
		try {
			if (library && id) {
				try {
					await localSample(id, signal);
				} catch (cause) {
					if (!(cause instanceof DnError && cause.status === 404)) throw cause;
				}
			}
			if (!src && !signal.aborted) await providerSample(signal);
			if (!src && !signal.aborted) error = missing();
		} catch (e) {
			if (!signal.aborted)
				error = e instanceof DnError && e.status === 404 ? missing() : errorMessage(e);
		} finally {
			if (controller?.signal === signal) {
				controller = undefined;
				busy = false;
			}
		}
	}
	function started() {
		if (!active || document.hidden || !audio) {
			stopSample();
			return;
		}

		if (!reported && card?.album.group) {
			reported = true;
			void reportPick(session, card.album.group, 'sampled');
		}
	}
	function open() {
		opened = true;
		if (!src) void findSample();
		else if (compact) {
			request = latestRequest = Symbol();
			void tick().then(() => {
				if (request === latestRequest && active && opened) void audio?.play().catch(() => {});
			});
		}
	}
	function mediaError() {
		error = missing();
		if (src.startsWith('blob:')) URL.revokeObjectURL(src);
		src = '';
	}
	function close() {
		stopSample();
		opened = false;
	}
</script>

<svelte:document
	onvisibilitychange={() => {
		if (document.hidden) stopSample();
	}}
/>
{#snippet transport()}
	{#if src}
		<SampleTransport
			bind:audio
			{src}
			{title}
			label={song ? tr('Track sample', '曲の試聴') : tr('Album sample', 'アルバムの試聴')}
			onplaying={started}
			onintent={() => (request = latestRequest = Symbol())}
			onerror={mediaError}
		/>
	{/if}
	{#if busy && !src}<p role="status">{tr('Finding sample…', '試聴を検索中…')}</p>{/if}
	{#if error}<p role="status">{error}</p>{/if}
{/snippet}
{#if compact || !src}
	<button
		class={compact ? 'icon-button' : 'text-button'}
		disabled={busy || !active}
		aria-label={compact ? action + ' · ' + (song ?? album)?.title : action}
		onclick={open}
	>
		<Headphones size={17} aria-hidden="true" />{#if !compact}{action}{/if}
	</button>
{/if}
{#if compact}
	{#if opened && active}<PlayerSheet
			title={action}
			context={(song ?? album)?.artist}
			onclose={close}
		>
			{@render transport()}
		</PlayerSheet>{/if}
{:else}{@render transport()}{/if}

<style>
	.text-button {
		display: inline-flex;
		align-items: center;
		gap: 0.4rem;
		min-height: 44px;
	}
</style>
