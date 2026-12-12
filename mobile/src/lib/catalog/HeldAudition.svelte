<script lang="ts">
	import { uiText } from '../i18n';
	import SampleTransport from './SampleTransport.svelte';
	import { tick } from 'svelte';
	import { Headphones } from '@lucide/svelte';
	import { readSmallResponse } from '../readSmallResponse';
	import { apiAddress, type Session } from '../connection';
	import { errorMessage, path } from './catalog';
	let { session, fileId, name }: { session: Session; fileId: number; name: string } = $props();
	let src = $state(''),
		busy = $state(false),
		error = $state(''),
		audio = $state<HTMLAudioElement>();
	let controller = new AbortController();
	$effect(() => {
		// The same review row can be reused for another file or account.
		void fileId;
		void session.serverUrl;
		void session.token;
		controller = new AbortController();
		busy = false;
		src = error = '';
		return () => {
			controller.abort();
			audio?.pause();
			if (src) URL.revokeObjectURL(src);
		};
	});
	async function listen() {
		if (busy) return;
		const { signal } = controller;
		busy = true;
		error = '';
		try {
			if (!src) {
				const url = apiAddress(
					session.serverUrl,
					path('/api/v3/held/files/{file_id}/audio', { file_id: String(fileId) })
				);
				const result = await readSmallResponse(
					session.serverUrl,
					url,
					session.token,
					'preview',
					signal
				);
				if (result.status !== 206 || !result.data)
					throw Error('DN did not return a playable preview.');
				const blob = new Blob([Uint8Array.from(atob(result.data), (c) => c.charCodeAt(0))], {
					type: result.type
				});
				signal.throwIfAborted();
				src = URL.createObjectURL(blob);
				await tick();
			}
			if (!signal.aborted && !document.hidden) await audio?.play();
		} catch (e) {
			if (!signal.aborted) error = errorMessage(e);
		} finally {
			if (!signal.aborted) busy = false;
		}
	}
</script>

{#if !src}<button
		class="text-button"
		disabled={busy}
		aria-label={'Preview ' + name}
		onclick={listen}
		><Headphones size={16} aria-hidden="true" />{busy
			? uiText('Loading preview…')
			: uiText('Preview opening audio')}</button
	>
{:else}<SampleTransport
		bind:audio
		{src}
		title={name}
		label={'Audio preview of ' + name}
		onerror={() => {
			URL.revokeObjectURL(src);
			src = '';
			error = 'This file’s opening audio could not be played.';
		}}
	/>{/if}
{#if error}<p role="alert">{error}</p>{/if}
