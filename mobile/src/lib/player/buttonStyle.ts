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

export function buttonFeedback(section?: Section) {
	return (
		section?.buttonHaptics ??
		(section?.buttonStyle === 'deck' || section?.buttonStyle === 'round' ? 'soft' : 'off')
	);
}
