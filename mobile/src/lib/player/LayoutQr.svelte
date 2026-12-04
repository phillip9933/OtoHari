<script lang="ts">
	import { Capacitor } from '@capacitor/core';
	import { Camera, ImagePlus, QrCode, Share2 } from '@lucide/svelte';
	import { downloadFile, nativeDocuments } from '../documentFiles';
	import { uiText } from '../i18n';
	import { layoutQrImage } from './layoutQr';

	let { text, onimport }: { text?: string; onimport?: (file: File) => Promise<void> } = $props();
	let visible = $state(false),
		busy = $state(false),
		png = $state(''),
		error = $state('');
	let photo = $state<HTMLInputElement>(),
		screenshot = $state<HTMLInputElement>();

	$effect(() => {
		const layout = text;
		png = error = '';
		if (!visible || !layout) return;
		let current = true;
		void layoutQrImage(layout).then(
			(image) => {
				if (current) png = image;
			},
			(cause) => {
				if (current) error = cause.message;
			}
		);
		return () => {
			current = false;
		};
	});
	async function read(input: HTMLInputElement) {
		const file = input.files?.[0];
		input.value = '';
		if (!file || busy) return;
		busy = true;
		error = '';
		try {
			await onimport?.(file);
		} catch (cause) {
			error = cause instanceof Error ? cause.message : 'Could not read the QR code.';
		} finally {
			busy = false;
		}
	}
	async function share() {
		if (!png || busy) return;
		error = '';
		busy = true;
		try {
			if (Capacitor.isNativePlatform()) {
				await nativeDocuments.shareLayoutQr({ png: png.split(',')[1] });
			} else {
				const blob = await (await fetch(png)).blob();
				const file = new File([blob], 'OtoHari-layout.png', { type: 'image/png' });
				if (navigator.canShare?.({ files: [file] })) await navigator.share({ files: [file] });
				else downloadFile(blob, file.name);
			}
		} catch (cause) {
			if (!(cause instanceof DOMException && cause.name === 'AbortError'))
				error = 'Could not share the QR image.';
		} finally {
			busy = false;
		}
	}
</script>

{#if text}
	<button class="secondary" aria-expanded={visible} onclick={() => (visible = !visible)}
		><QrCode size={18} /> {uiText('Layout QR code')}</button
	>
	{#if visible && png}
		<img src={png} alt={uiText('OtoHari layout QR code')} />
		<button class="secondary" disabled={busy} onclick={share}
			><Share2 size={18} /> {uiText('Share QR image')}</button
		>
	{/if}
{:else if onimport}
	<div class="settings-actions">
		<button class="secondary" disabled={busy} onclick={() => photo?.click()}
			><Camera size={18} /> {uiText('Photograph QR code')}</button
		>
		<button class="secondary" disabled={busy} onclick={() => screenshot?.click()}
			><ImagePlus size={18} /> {uiText('Open QR image')}</button
		>
	</div>
	<input
		hidden
		bind:this={photo}
		type="file"
		accept="image/*"
		capture="environment"
		aria-label="Layout QR photo"
		onchange={(e) => read(e.currentTarget)}
	/>
	<input
		hidden
		bind:this={screenshot}
		type="file"
		accept="image/*"
		aria-label="Layout QR image"
		onchange={(e) => read(e.currentTarget)}
	/>
{/if}
{#if error}<p role="alert">{error}</p>{/if}

<style>
	img {
		display: block;
		width: min(100%, 25rem);
		height: auto;
		margin: 0.75rem auto;
		image-rendering: pixelated;
	}
</style>
