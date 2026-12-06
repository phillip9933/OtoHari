// Older WebViews have AbortController without the newer signal methods.
if (typeof AbortSignal.prototype.throwIfAborted !== 'function') {
	Object.defineProperty(AbortSignal.prototype, 'throwIfAborted', {
		configurable: true,
		writable: true,
		value(this: AbortSignal) {
			if (this.aborted)
				throw this.reason === undefined
					? new DOMException('The operation was aborted.', 'AbortError')
					: this.reason;
		}
	});
}

function abortWithReason(controller: AbortController, reason: unknown) {
	if (!('reason' in AbortSignal.prototype) && reason !== undefined)
		Object.defineProperty(controller.signal, 'reason', { value: reason });
	controller.abort(reason);
}

if (typeof AbortSignal.timeout !== 'function') {
	Object.defineProperty(AbortSignal, 'timeout', {
		configurable: true,
		writable: true,
		value(milliseconds: number) {
			const controller = new AbortController();
			setTimeout(() => {
				abortWithReason(controller, new DOMException('The operation timed out.', 'TimeoutError'));
			}, milliseconds);
			return controller.signal;
		}
	});
}

// Some phone WebViews support request deadlines but lack AbortSignal.any().
export function combineSignals(...sources: AbortSignal[]): AbortSignal {
	if (typeof AbortSignal.any === 'function') return AbortSignal.any(sources);

	const controller = new AbortController();
	function forward(this: AbortSignal) {
		for (const source of sources) source.removeEventListener('abort', forward);
		abortWithReason(controller, this.reason);
	}
	const stopped = sources.find((source) => source.aborted);
	if (stopped) abortWithReason(controller, stopped.reason);
	else for (const source of sources) source.addEventListener('abort', forward, { once: true });
	return controller.signal;
}
