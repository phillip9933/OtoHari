import type { Section } from '../boards/layout';

// Use the active player's foreground/background pair, including its artwork palette.
export function controlColors(section?: Section) {
	if (!section?.controlColorMode) return;
	const custom = section.controlColorMode === 'custom';
	return {
		face: (custom && section.controlFaceColor) || 'var(--artwork-control-face, var(--text))',
		indicator: (custom && section.controlIndicatorColor) || 'var(--artwork-control-indicator, var(--bg))'
	};
}
