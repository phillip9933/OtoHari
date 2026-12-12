import type { Section } from '../boards/layout';

export type PlayerLook = {
	style: 'classic' | 'record' | 'turntable' | 'cassette';
	finish: NonNullable<Section['artworkFinish']>;
	haptics: NonNullable<Section['buttonHaptics']>;
	dials: boolean;
};
const key = 'otohari.now-playing-look.v1';
const defaults: PlayerLook = {
	style: 'classic',
	finish: 'graphite',
	haptics: 'soft',
	dials: false
};

function readPlayerLook(): PlayerLook {
	try {
		const saved = JSON.parse(localStorage.getItem(key) || '{}') as
			(Partial<Omit<PlayerLook, 'style' | 'finish'>> & { style?: string; finish?: string }) | null;
		const style = saved?.style;
		return {
			style:
				style === 'turntable' || style === 'cassette'
					? style
					: style === 'record' || style === 'receiver'
						? 'record'
						: 'classic',
			finish: saved?.finish === 'silver' || saved?.finish === 'metal' ? 'silver' : defaults.finish,
			haptics:
				saved?.haptics === 'off' || saved?.haptics === 'firm' ? saved.haptics : defaults.haptics,
			dials: saved?.dials === true
		};
	} catch {
		return defaults;
	}
}

// Before item styling, a single device preference replaced the whole portrait player.
// A saved wide layout already took precedence over that preset.
export function inheritPlayerLook(sections: Section[], useDeck: boolean): Section[] {
	const look = readPlayerLook();
	const style = useDeck ? look.style : 'classic';
	if (style === 'classic' && !look.dials) return sections;
	return sections.map((section) => {
		if (style !== 'classic' && section.id === 'player-artwork')
			return {
				artworkStyle: style === 'record' ? 'turntable' : style,
				artworkFinish: look.finish,
				buttonHaptics: look.haptics,
				...section
			};
		if (
			style !== 'classic' &&
			[
				'player-transport',
				'player-modes',
				'player-play',
				'player-pause',
				'player-toggle',
				'player-next',
				'player-previous',
				'player-shuffle',
				'player-repeat'
			].includes(section.id)
		)
			return {
				buttonStyle: style === 'record' ? 'round' : 'deck',
				buttonHaptics: look.haptics,
				...section
			};
		if (look.dials && ['player-timeline', 'player-seek'].includes(section.id))
			return { rotary: true, buttonHaptics: look.haptics, ...section };
		return section;
	});
}
