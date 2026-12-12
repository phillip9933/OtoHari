import type { PlayerLayoutTarget, Section } from '../boards/layout';
import {
	defaultGridLayout,
	GRID_COLUMNS,
	GRID_ROWS,
	type GridRect,
	type GridSection
} from './grid';

export const builtInPlayerPresets = [
	['classic', 'Classic (default)', 'クラシック（標準）'],
	['cassette', 'Cassette deck', 'カセットデッキ'],
	['pocket-tape', 'Pocket cassette', 'ポケットカセット'],
	['portable-tape', 'Portable cassette', 'ポータブルカセット'],
	['recorder-tape', 'Cassette recorder', 'カセットレコーダー'],
	['turntable', 'Record player', 'レコードプレーヤー'],
	['halo', 'Halo turntable', 'ヘイローターンテーブル'],
	['studio-cd', 'Studio CD deck', 'スタジオCDデッキ'],
	['clear-cd', 'Clear lid CD deck', 'クリアリッドCDデッキ'],
	['cd', 'Portable CD player', 'ポータブルCDプレーヤー']
] as const;

type Preset = (typeof builtInPlayerPresets)[number][0];
type DeckPreset = Exclude<Preset, 'classic'>;

const hardware: Record<
	DeckPreset,
	Pick<
		Section,
		| 'artworkStyle'
		| 'artworkFinish'
		| 'playerFinish'
		| 'deckDesign'
		| 'mediaLabel'
		| 'mediaOrientation'
		| 'cassetteDesign'
		| 'cdDesign'
	>
> = {
	cassette: { artworkStyle: 'cassette', artworkFinish: 'graphite', playerFinish: 'graphite' },
	'pocket-tape': {
		artworkStyle: 'cassette',
		artworkFinish: 'berry',
		mediaOrientation: 'vertical',
		playerFinish: 'graphite',
		mediaLabel: 'track'
	},
	'portable-tape': {
		artworkStyle: 'cassette', artworkFinish: 'cobalt', mediaOrientation: 'vertical',
		cassetteDesign: 'portable', playerFinish: 'graphite', mediaLabel: 'track'
	},
	'recorder-tape': {
		artworkStyle: 'cassette', artworkFinish: 'silver', mediaOrientation: 'vertical',
		cassetteDesign: 'deck', playerFinish: 'graphite', mediaLabel: 'track'
	},
	turntable: { artworkStyle: 'turntable', artworkFinish: 'walnut', playerFinish: 'walnut' },
	halo: {
		artworkStyle: 'turntable',
		artworkFinish: 'graphite',
		playerFinish: 'graphite',
		deckDesign: 'halo'
	},
	'studio-cd': {
		artworkStyle: 'cd',
		artworkFinish: 'silver',
		playerFinish: 'graphite',
		mediaLabel: 'track'
	},
	'clear-cd': { artworkStyle: 'cd', artworkFinish: 'ivory', playerFinish: 'graphite' },
	cd: { artworkStyle: 'cd', artworkFinish: 'graphite', playerFinish: 'graphite', cdDesign: 'portable' }
};
const transport = new Set([
	'player-toggle',
	'player-previous',
	'player-next'
]);

type Position = [x: number, y: number, w: number, h: number];
const pocket: Record<string, Position> = {
	close: [1, 0, 4, 4],
	favorite: [26, 0, 4, 4],
	toggle: [23, 5, 6, 6],
	previous: [23, 12, 6, 5],
	next: [23, 18, 6, 5],
	queue: [23, 24, 6, 5],
	timeline: [2, 30, 26, 4],
	volume: [2, 35, 9, 4],
	repeat: [11, 35, 4, 4],
	shuffle: [15, 35, 4, 4],
	output: [19, 35, 4, 4],
	lyrics: [23, 35, 3, 4],
	more: [26, 35, 4, 4]
};
const compact: Record<string, Position> = {
	close: [1, 0, 4, 4],
	volume: [8, 0, 13, 4],
	output: [25, 0, 4, 4],
	title: [3, 24, 18, 2],
	artist: [3, 26, 18, 2],
	elapsed: [22, 24, 6, 4],
	timeline: [3, 28, 24, 3],
	previous: [3, 31, 7, 6],
	toggle: [11, 31, 8, 6],
	next: [20, 31, 7, 6],
	repeat: [2, 37, 4, 3],
	shuffle: [6, 37, 4, 3],
	favorite: [10, 37, 4, 3],
	lyrics: [14, 37, 4, 3],
	queue: [18, 37, 4, 3],
	more: [22, 37, 5, 3]
};
const portableCd: Record<string, Position> = {
	close: [1, 0, 4, 4], output: [25, 0, 4, 4], more: [25, 4, 4, 4],
	previous: [4, 23, 6, 5], toggle: [12, 23, 6, 5], next: [20, 23, 6, 5],
	title: [3, 28, 24, 2], artist: [3, 30, 24, 2], timeline: [3, 32, 24, 3],
	volume: [2, 35, 9, 4], repeat: [11, 35, 3, 4], shuffle: [14, 35, 3, 4],
	lyrics: [17, 35, 3, 4], queue: [20, 35, 3, 4], favorite: [23, 35, 4, 4]
};
const vinyl: Record<string, Position> = {
	close: [1, 0, 4, 4],
	lyrics: [13, 0, 4, 4],
	queue: [17, 0, 4, 4],
	output: [21, 0, 4, 4],
	more: [25, 0, 4, 4],
	volume: [2, 28, 8, 4],
	title: [11, 28, 17, 2],
	artist: [11, 30, 17, 2],
	timeline: [2, 32, 26, 3],
	shuffle: [1, 35, 5, 5],
	previous: [7, 35, 5, 5],
	toggle: [13, 35, 6, 5],
	next: [20, 35, 5, 5],
	repeat: [25, 35, 5, 5]
};

function place([x, y, w, h]: Position): GridRect {
	return { x, y, w, h };
}

export function playerPreset(id: string, target: PlayerLayoutTarget): GridSection[] {
	let tiles = defaultGridLayout(target);
	const preset = builtInPlayerPresets.find(([key]) => key === id)?.[0];
	if (!preset || preset === 'classic') return tiles;

	const art = tiles.find((tile) => tile.id === 'player-artwork')!;
	const appearance = hardware[preset];
	const cassette = appearance.artworkStyle === 'cassette';
	const cd = appearance.artworkStyle === 'cd';
	const full = preset !== 'turntable';
	const wide = target === 'player-wide';
	const original = art.grid;
	Object.assign(art, appearance, { artworkBehind: true });
	if (full) art.grid = { x: 0, y: 0, w: GRID_COLUMNS, h: GRID_ROWS };

	const portrait =
		!wide &&
		(['pocket-tape', 'portable-tape', 'recorder-tape'].includes(preset)
			? pocket
			: preset === 'halo' ? vinyl : preset === 'cd' ? portableCd : cd ? compact : undefined);
	const volume: GridSection = {
		id: 'player-volume',
		title: '',
		preview: true,
		rotary: !portrait,
		grid: full
			? wide
				? { x: 16, y: 7, w: 2, h: 5 }
				: { x: 24, y: 1, w: 5, h: 5 }
			: { x: original.x + original.w - 4, y: original.y + original.h - 4, w: 4, h: 4 }
	};
	if (portrait) {
		const old = new Map(tiles.map((tile) => [tile.id, tile]));
		old.set(volume.id, volume);
		tiles = [
			art,
			...Object.entries(portrait).map(([field, rect]) => {
				const id = 'player-' + field;
				return { id, title: '', preview: true, ...old.get(id), grid: place(rect) };
			})
		];
	} else {
		if (cassette) tiles = tiles.filter((tile) => tile.id !== 'player-title' && tile.id !== 'player-artist');
		tiles.push(volume);
	}

	for (const tile of tiles) {
		if (tile.id === 'player-repeat' || tile.id === 'player-shuffle') tile.iconSize = 22;
		if (transport.has(tile.id)) {
			tile.buttonStyle = cassette ? 'piano' : preset === 'cd' ? 'recessed' : cd ? 'keycap' : preset === 'halo' ? 'glass' : 'glass-round';
			tile.buttonFinish = cassette ? 'piano-black' : preset === 'halo' || preset === 'cd' ? 'black' : 'silver';
			if (portrait && ['player-previous', 'player-toggle', 'player-next'].includes(tile.id)) {
				tile.iconMode = 'fill';
				tile.buttonOrientation = preset === 'halo' || preset === 'cd' ? 'horizontal' : 'vertical';
				if ((cd && preset !== 'cd') || cassette) {
					tile.showLabel = true;
					tile.labelName =
						tile.id === 'player-toggle'
							? 'PLAY / PAUSE'
							: tile.id === 'player-previous'
								? 'PREV'
								: 'NEXT';
				}
			}
			if (tile.id === 'player-toggle') {
				if (cassette) tile.buttonColor = preset === 'portable-tape' ? '#c76722'
					: preset === 'recorder-tape' ? '#a32d25' : '#247976';
				if (cd && preset !== 'cd') tile.buttonColor = preset === 'studio-cd' ? '#335b70' : '#9a4c35';
				if (cd) tile.buttonIconColor = '#fff2d9';
			}
		}
		if (tile.id === 'player-timeline') {
			tile.seekStyle = preset === 'cd' ? 'lcd' : cassette || cd ? 'meter' : preset === 'turntable' ? 'glow' : 'fader';
			if (tile.seekStyle === 'fader') tile.faderOpacity = 0;
			if (portrait && cd) {
				tile.showElapsed = preset === 'cd';
				tile.showDuration = preset === 'cd';
			}
		}
		if (tile.id === 'player-title' && full)
			tile.infoStyle = preset === 'cd' ? 'sleeve' : cd ? 'label' : cassette ? 'display' : 'engraved';
		if (tile.id === 'player-artist' && full) tile.infoStyle = preset === 'cd' ? 'sleeve' : cd ? 'label' : 'engraved';
		if (preset === 'turntable' && ['player-title', 'player-artist'].includes(tile.id)) {
			tile.infoStyle = 'sleeve';
			tile.textSize = 'small';
		}
		if (portrait && cd && tile.id === 'player-title') tile.vAlign = 'end';
		if (portrait && cd && tile.id === 'player-artist') tile.textSize = 'small';
		if (tile.id === 'player-elapsed') tile.infoStyle = 'display';
		if (preset === 'halo' && portrait && ['player-title', 'player-artist'].includes(tile.id))
			tile.align = 'end';
	}
	return tiles;
}
