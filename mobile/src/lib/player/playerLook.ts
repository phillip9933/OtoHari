import { writable } from 'svelte/store';

export const playerLooks = {
	classic: ['Classic', 'クラシック'],
	record: ['Record deck', 'レコードデッキ'],
	turntable: ['Turntable', 'ターンテーブル'],
	cassette: ['Cassette deck', 'カセットデッキ']
} as const;

export const deckFinishes = {
	graphite: ['Graphite', 'グラファイト'],
	silver: ['Satin silver', 'サテンシルバー']
} as const;

export const deckHaptics = {
	off: ['Off', 'オフ'],
	soft: ['Soft', '弱'],
	firm: ['Firm', '強']
} as const;

export type PlayerLook = {
	style: keyof typeof playerLooks;
	finish: keyof typeof deckFinishes;
	haptics: keyof typeof deckHaptics;
	dials: boolean;
};

const key = 'otohari.now-playing-look.v1';
const defaults: PlayerLook = {
	style: 'classic',
	finish: 'graphite',
	haptics: 'soft',
	dials: false
};

function restore(): PlayerLook {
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

const preference = writable(restore());
export const playerLook = { subscribe: preference.subscribe };

export function setPlayerLook(changes: Partial<PlayerLook>) {
	preference.update((current) => {
		const next = { ...current, ...changes };
		localStorage.setItem(key, JSON.stringify(next));
		return next;
	});
}
