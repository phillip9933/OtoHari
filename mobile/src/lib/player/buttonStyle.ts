import type { Section } from '../boards/layout';
import { isNavigation, trackToolFields } from './layout';

const actions = new Set([
	'player-previous',
	'player-play',
	'player-pause',
	'player-toggle',
	'player-next',
	'player-repeat',
	'player-shuffle',
	'player-transport',
	'player-modes',
	'player-levels',
	'player-track-radio',
	'player-more',
	'player-lyrics',
	'player-sleep',
	'player-up-next'
]);

export function supportsButtonStyle(id: string) {
	return (
		actions.has(id) ||
		(isNavigation(id) && id !== 'player-menu') ||
		(id !== 'player-quality' && trackToolFields.some((field) => field.id === id))
	);
}

// Resolve at display time so saved layouts and newly added actions follow the deck.
// An explicit style (including Outline) always wins.
export function deckKey(art: Section | undefined, id: string): Section['buttonStyle'] {
	if (!art?.artworkBehind || !supportsButtonStyle(id)) return;
	switch (art.artworkStyle) {
		case 'turntable':
			return art.deckDesign === 'halo' ? 'glass' : 'push';
		case 'cassette':
			return 'keycap';
		case 'cd':
			return art.cdDesign === 'portable' ? 'recessed' : 'deck';
	}
}

export function buttonFeedback(section?: Section) {
	return (
		section?.buttonHaptics ??
		(section?.buttonStyle && section.buttonStyle !== 'outline' ? 'soft' : 'off')
	);
}
