export type SwipeDirection = 'previous' | 'next';
type Skip = (direction: SwipeDirection, dragOffset: number) => void;

export function swipeTracks(node: HTMLElement, skip: Skip | undefined) {
	return horizontalSwipe(node, skip, 36);
}

export function swipeDetailPages(node: HTMLElement, skip: Skip | undefined) {
	// Leave the very edge to the system gesture.
	return horizontalSwipe(node, skip, 10);
}

// A catalog swipe must not steal horizontal scrolling or the detail pager.
function settingsSurface(target: Element) {
	if (
		target.closest('footer, [data-part="detail-swipe-content"], [data-layout-drag], [data-reorder-grip], [contenteditable=true], [data-inline-choice]') ||
		document.querySelector('dialog[open], [role=dialog]:not([hidden]), [data-selection-group].choosing')
	) return false;
	for (let el: Element | null = target; el && el.tagName !== 'MAIN'; el = el.parentElement) {
		if (el.scrollWidth > el.clientWidth + 1 && /^(auto|scroll)$/.test(getComputedStyle(el).overflowX))
			return false;
	}
	return true;
}

type SettingsSwipe = {
	direction: 'open' | 'close';
	move: (direction: 'open' | 'close', distance: number) => void;
	release: (direction: 'open' | 'close', commit: boolean) => void;
};
export function swipeSettings(node: HTMLElement, action: SettingsSwipe | undefined) {
	function navigate() {
		if (action) action.release(action.direction, true);
	}
	const swipe = horizontalSwipe(node, action && navigate, 12, {
		canStart: settingsSurface,
		move(dx) {
			if (action) action.move(action.direction, dx);
		},
		cancel() {
			if (action) action.release(action.direction, false);
		},
		direction: () => action?.direction === 'open' ? 'next' : 'previous'
	});
	return {
		update(next: SettingsSwipe | undefined) {
			if (action?.direction !== next?.direction) swipe.update(undefined);
			action = next;
			swipe.update(action && navigate);
		},
		destroy: swipe.destroy
	};
}

function horizontalSwipe(
	node: HTMLElement,
	skip: Skip | undefined,
	systemBackInset: number,
	filter?: {
		canStart: (target: Element) => boolean;
		direction: () => SwipeDirection;
		move: (dx: number) => void;
		cancel: () => void;
	}
) {
	let origin: Touch | undefined;
	let claimed = false;
	let started = 0;
	let dragOffset = 0;
	// A slow Android drag can lose its next cancelable move to native scrolling
	// before reaching 10px. Decide the axis earlier, not the navigation outcome.
	const threshold = filter ? 5 : 10;
	function reset(committed = false) {
		origin = undefined;
		dragOffset = 0;
		if (!claimed) return;
		claimed = false;
		if (filter) {
			if (!committed) filter.cancel();
			return;
		}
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
			if (filter && (!(event.target instanceof Element) || !filter.canStart(event.target)))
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
		if (!claimed && Math.max(Math.abs(dx), dy) >= (filter ? threshold : 8) && Math.abs(dx) < dy * 1.2) {
			reset();
			return 0;
		}
		const expected = filter?.direction();
		if (expected && dx !== 0 && expected !== (dx < 0 ? 'next' : 'previous')) {
			if (!claimed && Math.abs(dx) >= threshold) reset();
			return 0;
		}
		return dx;
	}
	node.addEventListener(
		'touchmove',
		(event) => {
			if (event.touches.length !== 1 || !event.cancelable || event.defaultPrevented) return reset();
			const dx = distance(event.touches[0]);
			if (!claimed && Math.abs(dx) < threshold) return;
			claimed = true;
			event.preventDefault();
			if (filter) return filter.move(dx);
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
			const commit = handled && !event.defaultPrevented && (Math.abs(dx) >= 52 || flick);
			reset(commit);
			if (!handled || event.defaultPrevented) return;
			if (event.cancelable) event.preventDefault();
			if (commit) skip?.(dx < 0 ? 'next' : 'previous', offset);
		},
		active
	);
	node.addEventListener('touchcancel', () => reset(), passive);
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
