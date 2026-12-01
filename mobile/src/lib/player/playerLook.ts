import { writable } from 'svelte/store';

export const playerLooks = {
	classic: ['Classic', 'クラシック'],
	cassette: ['Cassette deck', 'カセットデッキ'],
	turntable: ['Turntable', 'ターンテーブル'],
	receiver: ['Hi-fi receiver', 'ハイファイレシーバー']
} as const;

export const controlFinishes = {
	standard: ['Standard', '標準'],
	deck: ['Deck keys', 'デッキキー'],
	metal: ['Machined metal', 'メタル']
} as const;

export type PlayerLook = {
	style: keyof typeof playerLooks;
	finish: keyof typeof controlFinishes;
	dials: boolean;
};

const key = 'otohari.now-playing-look.v1';
const defaults: PlayerLook = { style: 'classic', finish: 'standard', dials: false };

function restore(): PlayerLook {
	try {
		const saved = JSON.parse(localStorage.getItem(key) || '{}') as Partial<PlayerLook> | null;
		return {
			style: saved?.style && Object.hasOwn(playerLooks, saved.style) ? saved.style : defaults.style,
			finish:
				saved?.finish && Object.hasOwn(controlFinishes, saved.finish)
					? saved.finish
					: defaults.finish,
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
