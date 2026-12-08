<script lang="ts">
	import { ChevronLeft } from '@lucide/svelte';
	import { uiText } from '../i18n';
	import { onMount, type Snippet } from 'svelte';
	let {
		title,
		onclose,
		busy = false,
		page = false,
		dismissOnBackdrop = false,
		action,
		footer,
		children
	}: {
		title: string;
		onclose: () => void;
		busy?: boolean;
		page?: boolean;
		dismissOnBackdrop?: boolean;
		action?: Snippet;
		footer?: Snippet;
		children: Snippet;
	} = $props();
	let dialog: HTMLDialogElement;
	let pressedOutside = false;

	function isBackdrop(event: MouseEvent) {
		if (event.target !== dialog) return false;
		const bounds = dialog.getBoundingClientRect();
		return (
			event.clientX < bounds.left ||
			event.clientX > bounds.right ||
			event.clientY < bounds.top ||
			event.clientY > bounds.bottom
		);
	}
	function dismissBackdrop(node: HTMLDialogElement) {
		const pointerdown = (event: PointerEvent) => {
			if (event.isPrimary)
				pressedOutside = dismissOnBackdrop && event.button === 0 && isBackdrop(event);
		};
		const click = (event: MouseEvent) => {
			if (pressedOutside && isBackdrop(event)) dismiss(event);
			pressedOutside = false;
		};
		const cancel = () => (pressedOutside = false);
		node.addEventListener('pointerdown', pointerdown);
		node.addEventListener('pointercancel', cancel);
		node.addEventListener('click', click);
		return {
			destroy() {
				node.removeEventListener('pointerdown', pointerdown);
				node.removeEventListener('pointercancel', cancel);
				node.removeEventListener('click', click);
			}
		};
	}
	function dismiss(event: Event) {
		event.preventDefault();
		event.stopImmediatePropagation();
		if (!busy) onclose();
	}
	onMount(() => {
		dialog.showModal();
		function key(event: KeyboardEvent) {
			if (event.key === 'Escape') dismiss(event);
		}
		window.addEventListener('dn-back', dismiss, true);
		window.addEventListener('keydown', key, true);
		return () => {
			window.removeEventListener('dn-back', dismiss, true);
			window.removeEventListener('keydown', key, true);
			dialog.close();
		};
	});
</script>

<dialog
	class:page
	bind:this={dialog}
	use:dismissBackdrop
	aria-label={title}
	oncancel={dismiss}
	data-part="playlist-dialog"
>
	<header>
		{#if page}<button
				type="button"
				class="icon-button"
				aria-label={uiText('Back')}
				disabled={busy}
				onclick={onclose}><ChevronLeft size={23} /></button
			>{/if}
		<h2>{title}</h2>
		{#if action}<div class="header-action">{@render action()}</div>{/if}
	</header>
	{@render children()}
	{#if footer}<footer>{@render footer()}</footer>{/if}
</dialog>

<style>
	dialog {
		width: min(calc(100% - 2rem), 26rem);
		max-height: 80dvh;
		padding: 1.25rem;
		border: 1px solid var(--line);
		border-radius: var(--radius);
		color: var(--text);
		background: var(--surface);
	}
	dialog.page {
		inset: 0;
		box-sizing: border-box;
		margin: 0;
		width: 100%;
		height: 100dvh;
		max-width: none;
		max-height: none;
		border: 0;
		border-radius: 0;
		overflow-y: auto;
		background: var(--bg);
		padding: env(safe-area-inset-top)
			max(var(--gap), calc((100% - 36rem) / 2), env(safe-area-inset-right))
			calc(var(--gap) + env(safe-area-inset-bottom))
			max(var(--gap), calc((100% - 36rem) / 2), env(safe-area-inset-left));
	}
	.page header {
		display: flex;
		align-items: center;
		gap: 0.35rem;
		padding-block: 0.35rem;
	}
	.page header .icon-button {
		color: var(--text);
		background: transparent;
		border: 0;
		box-shadow: none;
	}
	footer {
		display: flex;
		justify-content: flex-end;
		margin-block-start: 0.75rem;
	}
	.header-action {
		margin-inline-start: auto;
	}
	.page h2 {
		margin: 0;
	}
	dialog::backdrop {
		background: color-mix(in srgb, var(--bg) 76%, transparent);
	}
	h2 {
		margin: 0 0 1rem;
	}
	dialog :global(.actions) {
		display: flex;
		gap: 0.5rem;
		flex-wrap: wrap;
		margin-top: 1rem;
	}
	dialog :global(label) {
		display: grid;
		gap: 0.3rem;
		margin-block: 0.65rem;
	}
	dialog :global(select),
	dialog :global(input) {
		width: 100%;
		min-width: 0;
	}
</style>
