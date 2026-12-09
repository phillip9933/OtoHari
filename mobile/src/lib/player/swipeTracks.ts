export type SwipeDirection = 'previous' | 'next';
type Skip = (direction: SwipeDirection, dragOffset: number) => void;

export function swipeTracks(node: HTMLElement, skip: Skip | undefined) {
	return horizontalSwipe(node, skip, 36);
}

export function swipeDetailPages(node: HTMLElement, skip: Skip | undefined) {
	// Leave the very edge to the system gesture.
	return horizontalSwipe(node, skip, 10);
}

function horizontalSwipe(node: HTMLElement, skip: Skip | undefined, systemBackInset: number) {
	let origin: Touch | undefined;
	let claimed = false;
	let started = 0;
	let dragOffset = 0;
	function reset() {
		origin = undefined;
		dragOffset = 0;
		if (!claimed) return;
		claimed = false;
		node.removeAttribute('data-track-dragging');
		node.style.removeProperty('--track-drag');
	}
	const listeners = new AbortController();
	const passive = { signal: listeners.signal, passive: true };
	const active = { signal: listeners.signal, passive: false };
	node.addEventListener(
		'touchstart',
		(event) => {
			reset();
			if (!skip || event.defaultPrevented || event.touches.length !== 1) return;
			// Titles and transport buttons allow swiping. Leave sliders, lyrics and queues alone.
			if (
				event.target instanceof Element &&
				event.target.closest('input, select, textarea, [role="slider"], [role="combobox"], dialog, [data-gesture-scroll]')
			)
				return;
			const touch = event.touches[0];
			const bounds = node.closest('[data-part="app"]')?.getBoundingClientRect();
			if (
				touch.clientX <= (bounds?.left ?? 0) + systemBackInset ||
				touch.clientX >= (bounds?.right ?? window.innerWidth) - systemBackInset
			)
				return;
			started = event.timeStamp;
			origin = touch;
		},
		passive
	);
	function distance(touch: Touch) {
		if (!origin || origin.identifier !== touch.identifier) return 0;
		const dx = touch.clientX - origin.clientX;
		const dy = Math.abs(touch.clientY - origin.clientY);
		if (!claimed && Math.max(Math.abs(dx), dy) >= 8 && Math.abs(dx) < dy * 1.2) {
			reset();
			return 0;
		}
		return dx;
	}
	node.addEventListener(
		'touchmove',
		(event) => {
			if (event.touches.length !== 1 || !event.cancelable || event.defaultPrevented) return reset();
			const dx = distance(event.touches[0]);
			if (!claimed && Math.abs(dx) < 10) return;
			claimed = true;
			event.preventDefault();
			node.setAttribute('data-track-dragging', '');
			// Follow small movements closely, then taper off on long drags.
			dragOffset = 64 * Math.tanh(dx / 80);
			node.style.setProperty('--track-drag', dragOffset + 'px');
		},
		active
	);
	node.addEventListener(
		'touchend',
		(event) => {
			const dx =
				!event.touches.length && event.changedTouches.length === 1
					? distance(event.changedTouches[0])
					: 0;
			const handled = claimed || Math.abs(dx) >= 52;
			const flick =
				Math.abs(dx) >= 32 && Math.abs(dx) / Math.max(1, event.timeStamp - started) >= 0.45;
			const offset = dragOffset;
			reset();
			if (!handled || event.defaultPrevented) return;
			if (event.cancelable) event.preventDefault();
			if (Math.abs(dx) >= 52 || flick) skip?.(dx < 0 ? 'next' : 'previous', offset);
		},
		active
	);
	node.addEventListener('touchcancel', reset, passive);
	return {
		update(next: Skip | undefined) {
			if (next === skip) return;
			reset();
			skip = next;
		},
		destroy() {
			listeners.abort();
			reset();
		}
	};
}
