import { Capacitor } from '@capacitor/core';
import { App } from '@capacitor/app';
import type { Session } from '../connection';

import { nativePlayer } from './native';

export function widgetLinks(account: () => Session | null | undefined, showPlayer: () => void) {
	let pending = '';
	let stopped = false;
	async function consume() {
		const current = account();
		if (!current?.userId || !pending || stopped) return;
		const url = pending;
		pending = '';
		// The widget build registers the installed bundle ID plus ".widgets".
		// The native handler also verifies the account and current queue occurrence.
		const { id } = await App.getInfo();
		if (stopped || account() !== current || !url.startsWith(id + '.widgets://player/')) return;
		const result = await nativePlayer.widgetAction({
			url,
			serverUrl: current.serverUrl,
			userId: current.userId
		});
		if (!stopped && result.opened && account() === current) showPlayer();
	}
	function receive(url?: string) {
		if (!url || stopped || !url.includes('.widgets://player/')) return;
		pending = url;
		void consume().catch(() => {});
	}
	if (Capacitor.getPlatform() !== 'ios') return { consume, stop() {} };
	let received = false;
	const handle = App.addListener('appUrlOpen', ({ url }) => {
		received = true;
		receive(url);
	});
	void handle
		.then(() => App.getLaunchUrl())
		.then((launch) => {
			if (!received) receive(launch?.url);
		})
		.catch(() => {});
	return {
		consume,
		stop() {
			stopped = true;
			void handle.then((event) => event.remove()).catch(() => {});
		}
	};
}
