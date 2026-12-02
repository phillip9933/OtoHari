import { writable } from 'svelte/store';

export const visualizerStyles = {
	stereo: ['Stereo levels', 'ステレオレベル'],
	spectrum: ['Frequency spectrum', '周波数スペクトラム'],
	mirror: ['Mirrored bars', 'ミラーバー'],
	radial: ['Radial spectrum', '円形スペクトラム'],
	history: ['Level history', '音量の推移'],
	aurora: ['Aurora ribbons', 'オーロラリボン'],
	prism: ['Prism bloom', 'プリズムブルーム']
} as const;
export type VisualizerStyle = keyof typeof visualizerStyles;
const key = 'otohari.player.visualizer-mode';
function initialStyle(): VisualizerStyle | 'none' {
	try {
		const saved = localStorage.getItem(key);
		if (saved === 'none') return saved;
		if (saved && Object.hasOwn(visualizerStyles, saved)) return saved as VisualizerStyle;
		return localStorage.getItem('otohari.player.spectrum') === 'true' ? 'spectrum' : 'none';
	} catch {
		return 'none';
	}
}
const preference = writable(initialStyle());
export const artworkVisualizerStyle = { subscribe: preference.subscribe };
export function chooseVisualizer(value: string) {
	if (value !== 'none' && !Object.hasOwn(visualizerStyles, value)) return;
	preference.set(value as VisualizerStyle | 'none');
	try {
		localStorage.setItem(key, value);
	} catch {
		// The choice still applies for this session.
	}
}
