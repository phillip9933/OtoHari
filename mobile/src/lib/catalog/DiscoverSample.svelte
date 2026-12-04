<script module lang="ts">
	let latestRequest: symbol | undefined;
	let playingSample: HTMLAudioElement | undefined;
</script>

<script lang="ts">
	import { onDestroy, tick } from 'svelte';
	import { get } from 'svelte/store';
	import { apiAddress, DnError, getJson, type Session } from '../connection';
	import { readSmallResponse } from '../readSmallResponse';
	import { tr } from '../i18n';
	import { player } from '../player';
	import { path, errorMessage } from './catalog';
	import { reportPick } from './discoverInteractions';
	import type { DeckCard } from './discoveryWidgets';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';

	let { session, card, song, active, library = true }: {
		session: Session;
		card?: DeckCard;
		song?: { title: string; artist: string };
		active: boolean;
		library?: boolean;
	} = $props();
	let src = $state(''),
		title = $state(''),
		busy = $state(false),
		error = $state('');
	let audio = $state<HTMLAudioElement>();
	let reported = false;
	let request: symbol | undefined;
	const controller = new AbortController();
	const missing = () =>
		tr(
			'No sample available for this selection.',
			'この項目の試聴は利用できません。'
		);
	function stopSample() {
		if (latestRequest === request) latestRequest = undefined;
		audio?.pause();
	}
	$effect(() => {
		if (!active) stopSample();
	});
	onDestroy(() => {
		controller.abort();
		stopSample();
		if (playingSample === audio) playingSample = undefined;
		if (src.startsWith('blob:')) URL.revokeObjectURL(src);
	});
	async function providerSample() {
		const target = song ?? card?.album;
		if (!target?.artist || !target.title) return;
		const signal = controller.signal;
		let clip;
		if (song) {
			const result = await getJson<components['schemas']['TrackPreviewResponse']>(
				session, path('/api/v3/discover/track-preview', {}, { artist: target.artist, track: target.title }), signal
			);
			clip = { title: result.title ?? target.title, url: result.preview_url };
		} else {
			const result = await getJson<components['schemas']['AlbumPreviewResponse']>(
				session, path('/api/v3/discover/album-preview', {}, { artist: target.artist, album: target.title }), signal
			);
			const track = result.tracks?.find(track => safePreview(track.preview_url));
			if (track) clip = { title: track.title, url: track.preview_url };
		}
		if (!clip || !safePreview(clip.url)) return;
		signal.throwIfAborted();
		title = clip.title;
		src = clip.url;
		await tick();
		if (request === latestRequest && active && !document.hidden && !signal.aborted) {
			// A WebView can require another tap after the asynchronous lookup.
			await audio?.play().catch(() => {});
		}
	}
	function safePreview(value: unknown): value is string {
		if (typeof value !== 'string') return false;
		try {
			const url = new URL(value);
			return url.protocol === 'https:' && !url.username && !url.password;
		} catch {
			return false;
		}
	}
	async function localSample(id: string) {
		const page = await getJson<components['schemas']['TrackPage']>(
			session,
			path('/api/v3/library/albums/match/{mbid}', { mbid: id }, { limit: 1, offset: 0 }),
			controller.signal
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
			controller.signal
		);
		if (result.status !== 206 || !result.data) return;
		controller.signal.throwIfAborted();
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
		request = latestRequest = Symbol();
		const id = card?.album.localId || card?.album.group;
		try {
			if (library && id) {
				try {
					await localSample(id);
				} catch (cause) {
					if (!(cause instanceof DnError && cause.status === 404)) throw cause;
				}
			}
			if (!src && !controller.signal.aborted) await providerSample();
			if (!src) error = missing();
		} catch (e) {
			if (!controller.signal.aborted)
				error = e instanceof DnError && e.status === 404 ? missing() : errorMessage(e);
		} finally {
			busy = false;
		}
	}
	function started() {
		if (!active || document.hidden) {
			stopSample();
			return;
		}
		if (playingSample && playingSample !== audio) playingSample.pause();
		playingSample = audio;
		if (!reported && card?.album.group) {
			reported = true;
			void reportPick(session, card.album.group, 'sampled');
		}
		if (get(player).playing) void player.setPlaying(false).catch(() => {});
	}
	function limitSample() {
		if (!audio || audio.currentTime < 30) return;
		audio.pause();
		audio.currentTime = 0;
	}
</script>

<svelte:document
	onvisibilitychange={() => {
		if (document.hidden) stopSample();
	}}
/>
{#if src}
	<span>{title}</span>
	<audio
		bind:this={audio}
		controls
		preload="none"
		{src}
		onplaying={started}
		ontimeupdate={limitSample}
		onerror={() => {
			error = missing();
			if (src.startsWith('https:')) src = '';
		}}
		aria-label={song ? tr('Track sample', '曲の試聴') : tr('Album sample', 'アルバムの試聴')}
	></audio>
{:else}
	<button class="text-button" disabled={busy || !active} onclick={findSample}>{song ? tr('Preview track', '曲を試聴') : tr('Preview album', 'アルバムを試聴')}</button>
{/if}
{#if error}<p role="status">{error}</p>{/if}

<style>
	button {
		min-height: 44px;
		text-align: start;
		border-bottom: 1px solid var(--line);
	}
	audio {
		width: 100%;
	}
</style>
