type Actions = { choose: () => void; toggle: () => void };
const isControl = (target: EventTarget | null) =>
	target instanceof Element &&
	!!target.closest('button, input, select, [role=slider], [role=combobox]');

// Track real touch contact separately from mouse/pen: Android may cancel its pointer
// stream during a long press while the finger is still on the artwork.
export function artworkPress(node: HTMLElement, actions?: Actions) {
	const events = new AbortController();
	const options = { signal: events.signal, passive: true };
	let timer: ReturnType<typeof setTimeout>;
	let origin: { x: number; y: number } | undefined;
	let consumed = false;
	function cancel() {
		clearTimeout(timer);
		origin = undefined;
	}
	function choose() {
		cancel();
		consumed = true;
		actions?.choose();
	}
	function begin(target: EventTarget | null, point?: Touch | PointerEvent) {
		cancel();
		consumed = !point;
		if (!actions || !point || isControl(target)) return;
		origin = { x: point.clientX, y: point.clientY };
		timer = setTimeout(choose, 500);
	}
	function move(point?: Touch | PointerEvent) {
		if (origin && (!point || Math.hypot(origin.x - point.clientX, origin.y - point.clientY) > 10)) {
			consumed = true;
			cancel();
		}
	}
	node.addEventListener(
		'touchstart',
		(e) => begin(e.target, e.touches.length === 1 ? e.touches[0] : undefined),
		options
	);
	node.addEventListener(
		'touchmove',
		(e) => move(e.touches.length === 1 ? e.touches[0] : undefined),
		options
	);
	node.addEventListener(
		'touchend',
		(event) => {
			// A browser may suppress its synthesized click after scrolling. Finish a
			// stationary tap here and leave native controls and drags to their owners.
			if (origin && actions && !consumed && !event.touches.length) {
				consumed = true;
				if (event.cancelable) event.preventDefault();
				actions.toggle();
			}
			cancel();
		},
		{ signal: events.signal, passive: false }
	);
	node.addEventListener(
		'touchcancel',
		() => {
			consumed = true;
			cancel();
		},
		options
	);
	node.addEventListener(
		'pointerdown',
		(e) => {
			if (e.pointerType !== 'touch') begin(e.target, e.button === 0 && e.isPrimary ? e : undefined);
		},
		options
	);
	node.addEventListener(
		'pointermove',
		(e) => {
			if (e.pointerType !== 'touch') move(e);
		},
		options
	);
	for (const type of ['pointerup', 'pointercancel', 'pointerleave'] as const)
		node.addEventListener(
			type,
			(e) => {
				if (e.pointerType !== 'touch') cancel();
			},
			options
		);
	node.addEventListener(
		'contextmenu',
		(event) => {
			if (!actions || isControl(event.target)) return;
			event.preventDefault();
			if (!consumed || event.button === 2) choose();
		},
		{ signal: events.signal }
	);
	node.addEventListener(
		'click',
		(event) => {
			if (actions && !consumed && !event.defaultPrevented && !isControl(event.target))
				actions.toggle();
		},
		options
	);
	window.addEventListener('blur', cancel, options);
	return {
		update(next?: Actions) {
			if (!next) cancel();
			actions = next;
		},
		destroy() {
			cancel();
			events.abort();
		}
	};
}
