import { Capacitor } from '@capacitor/core';
import { nativePlayer } from './native';
import type { PlayerLook } from './playerLook';

export function deckFeedback(strength: PlayerLook['haptics'], kind: 'key' | 'dial') {
	if (strength === 'off' || !Capacitor.isNativePlatform()) return;
	void nativePlayer.deckFeedback({ strength, kind }).catch(() => {
		// The keys and dial still work on devices that cannot generate feedback.
	});
}
