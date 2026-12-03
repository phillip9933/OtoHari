import { readable } from 'svelte/store';
import { validYear } from './yearIndex';

const changes = new EventTarget();
const memory = new Map<string, number>();

/** The same phone can be used with multiple DN servers and listeners. */
export function yearBannerPreference(server: string, owner: string) {
	const key = 'otohari.year-banner.dismissed.' + JSON.stringify([server, owner]);
	function read() {
		const fallback = memory.get(key);
		if (fallback !== undefined) return fallback;
		try {
			const year = Number(localStorage.getItem(key));
			return validYear(year) ? year : 0;
		} catch {
			return 0;
		}
	}
	function write(year: number) {
		try {
			if (year) localStorage.setItem(key, String(year));
			else localStorage.removeItem(key);
			memory.delete(key);
		} catch {
			memory.set(key, year);
		}
		changes.dispatchEvent(new Event(key));
	}
	const value = readable(0, (set) => {
		const update = () => set(read());
		const external = (event: StorageEvent) => {
			if (event.key === key || event.key === null) {
				memory.delete(key);
				update();
			}
		};
		update();
		changes.addEventListener(key, update);
		window.addEventListener('storage', external);
		return () => {
			changes.removeEventListener(key, update);
			window.removeEventListener('storage', external);
		};
	});
	return {
		subscribe: value.subscribe,
		dismiss(year: number) {
			if (validYear(year) && year > read()) write(year);
		},
		restore: () => write(0)
	};
}
