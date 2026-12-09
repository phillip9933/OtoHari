<script lang="ts">
	import { Disc3, Library } from '@lucide/svelte';
	import type { Session } from '../connection';
	import { tr } from '../i18n';
	import { observeCover, recentCover } from './coverRequests';

	let {
		session,
		path,
		fallback,
		seed,
		cacheOnly = false,
		override,
		contain = false,
		libraryBadge = false,
		onimage
	}: {
		session: Session;
		path?: string;
		fallback?: string;
		seed: string;
		cacheOnly?: boolean;
		override?: string;
		contain?: boolean;
		libraryBadge?: boolean;
		onimage?: (image: HTMLImageElement) => void;
	} = $props();
	let element: HTMLSpanElement;
	let source = $state('');
	let hue = $derived(
		[...seed].reduce((hash, char) => (hash * 31 + char.charCodeAt(0)) >>> 0, 0) % 360
	);

	$effect(() => {
		const src = path,
			alternate = fallback,
			local = cacheOnly,
			account = session;
		let unsubscribe: (() => void) | undefined;
		let stopFallback: (() => void) | undefined;
		source = recentCover(account, src, local) || recentCover(account, alternate, local);
		if (!src || override) return;
		const observer = new IntersectionObserver(
			(entries) => {
				if (!entries.some((e) => e.isIntersecting)) return;
				observer.disconnect();
				unsubscribe = observeCover(
					account,
					src,
					(data) => {
						if (data) source = data;
						else if (alternate && !stopFallback)
							stopFallback = observeCover(
								account,
								alternate,
								(fallbackData) => (source = fallbackData),
								local
							);
					},
					local
				);
			},
			{ rootMargin: '450px 0px' }
		);
		observer.observe(element);
		return () => {
			unsubscribe?.();
			stopFallback?.();
			observer.disconnect();
		};
	});
</script>

<span
	class="cover"
	class:contain
	class:with-library-badge={libraryBadge}
	data-part="cover"
	bind:this={element}
	style:--cover-hue={hue}
	aria-hidden="true"
>
	{#if override || source}<img
			src={override || source}
			alt=""
			onload={onimage
				? (e) => {
						if (e.currentTarget instanceof HTMLImageElement) onimage?.(e.currentTarget);
					}
				: undefined}
			onerror={() => (source = '')}
		/>{:else}<Disc3 size="42%" strokeWidth={1.1} />{/if}
	{#if libraryBadge}
		<span
			class="library-badge"
			data-part="album-library-badge"
			title={tr('In your library', 'ライブラリにあります')}
			><Library size={13} aria-hidden="true" /></span
		>
	{/if}
</span>

<style>
	.cover {
		display: grid;
		place-items: center;
		width: 100%;
		aspect-ratio: 1;
		overflow: hidden;
		border-radius: var(--radius);
		background: linear-gradient(
			145deg,
			oklch(50% 0.1 var(--cover-hue)),
			oklch(28% 0.07 var(--cover-hue))
		);
		color: color-mix(in srgb, white 50%, transparent);
	}
	.with-library-badge {
		position: relative;
	}
	.library-badge {
		position: absolute;
		inset-block-start: 0.2rem;
		inset-inline-end: 0.2rem;
		display: grid;
		place-items: center;
		width: 1.4rem;
		height: 1.4rem;
		border: 1px solid var(--line);
		border-radius: 50%;
		background: var(--surface);
		box-shadow: 0 1px 4px #0006;
		color: var(--accent);
	}
	.contain img {
		object-fit: contain;
		background: var(--surface);
	}
	img {
		display: block;
		width: 100%;
		height: 100%;
		object-fit: cover;
	}
</style>
