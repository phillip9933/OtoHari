<script lang="ts">
	import { onDestroy, tick, type Snippet } from 'svelte';
	import { swipeDetailPages, type SwipeDirection } from '../player/swipeTracks';

	let {
		hidden = false,
		prepare,
		children
	}: {
		hidden?: boolean;
		prepare?: (direction: SwipeDirection) => (() => boolean) | undefined;
		children: Snippet;
	} = $props();

	let frame: HTMLDivElement, content: HTMLDivElement;
	let sliding = $state(false);
	let slide: Animation | undefined;

	$effect(() => {
		if (hidden || !prepare) slide?.cancel();
	});
	onDestroy(() => slide?.cancel());

	function shift(from: number, to: number, duration: number, easing: string) {
		return content.animate(
			[{ transform: 'translateX(' + from + 'px)' }, { transform: 'translateX(' + to + 'px)' }],
			{ duration, easing, fill: 'both' }
		);
	}

	async function commit(direction: SwipeDirection, offset: number) {
		if (sliding) return;
		const navigate = prepare?.(direction);
		if (!navigate) return;
		if (!content.animate || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
			navigate();
			return;
		}

		const sign = direction === 'next' ? -1 : 1;
		sliding = true;
		try {
			const exit = (slide = shift(
				offset,
				sign * frame.clientWidth,
				135,
				'cubic-bezier(0.4, 0, 0.75, 0.7)'
			));
			if (
				!(await exit.finished.then(
					() => true,
					() => false
				)) ||
				!navigate()
			)
				return;
			// Swap while the old page is offscreen, so resetting the vertical scroll stays out of view.
			await tick();
			if (hidden || !prepare || !content.isConnected || exit.playState === 'idle') return;
			slide = shift(-sign * frame.clientWidth, 0, 185, 'cubic-bezier(0.2, 0.8, 0.2, 1)');
			exit.cancel();
			await slide.finished.catch(() => {});
		} finally {
			slide?.cancel();
			slide = undefined;
			sliding = false;
		}
	}
</script>

<div
	bind:this={frame}
	{hidden}
	class:enabled={!!prepare}
	class:sliding
	use:swipeDetailPages={prepare && !sliding ? commit : undefined}
>
	<div bind:this={content} inert={sliding} class="detail-content" data-part="detail-swipe-content">
		{@render children()}
	</div>
</div>

<style>
	.enabled {
		/* Include the page gutters in the gesture area while keeping the content aligned. */
		margin-inline: calc(0px - var(--page-padding-inline, 0px));
		padding-inline: var(--page-padding-inline, 0px);
		overflow-x: clip;
		touch-action: pan-y pinch-zoom;
	}
	@media (prefers-reduced-motion: no-preference) {
		.enabled:not(.sliding) > .detail-content {
			translate: var(--track-drag, none);
			transition: translate 180ms cubic-bezier(0.2, 0.8, 0.2, 1);
		}
		.enabled:global([data-track-dragging]) > .detail-content {
			transition-duration: 0s;
		}
	}
</style>
