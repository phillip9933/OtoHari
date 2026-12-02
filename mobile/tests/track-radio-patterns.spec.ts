import { expect, test } from '@playwright/test';
import { mixNeighbours, type MixSeed } from '../src/lib/catalog/soundMix';

const signal = new AbortController().signal;
const song = (id: string, albumId?: string, album?: string) => ({
	id,
	artist: 'Wave',
	albumId,
	album
});

test('Album tour picks one song per identifiable album including the seed and earlier batches', async () => {
	const seed = song('seed', 'record', 'Release');
	const candidates: MixSeed[] = [
		song('same', 'record'),
		song('same-without-id', undefined, 'Release'),
		song('b', undefined, 'Tape'),
		song('b-identified', 'tape-id', 'tape'),
		song('b-id-only', 'tape-id'),
		song('d', 'first-mix', 'Compilation'),
		song('d-unknown', undefined, 'compilation'),
		song('e', 'other-mix', 'Compilation'),
		song('unidentified'),
		song('f', 'singles'),
		{ id: 'g', artist: 'Guests', album: 'Tape', albumArtist: 'WAVE' }
	];
	const find = async () => candidates;
	const batch = await mixNeighbours('albums', seed, [], find, signal);
	expect(batch.map((t) => t.id)).toEqual(['b', 'd', 'e', 'f']);
	candidates.push(song('h', 'later'));
	const more = await mixNeighbours('albums', seed, [seed, ...batch], find, signal);
	expect(more.map((t) => t.id)).toEqual(['h']);
});

test('Artist detour requires a named seed and picks other known artists in similarity order', async () => {
	const seed = { id: 'seed', artist: 'ＮＯＲＴＨ   Wind' };
	const candidates = [
		{ id: 'a', artist: ' North wind ' },
		{ id: 'b', artist: '' },
		{ id: 'c', artist: 'South' },
		{ id: 'd', artist: 'East' },
		{ id: 'e', artist: 'West' }
	];
	const fresh = await mixNeighbours(
		'detour',
		seed,
		[candidates[2]],
		async () => candidates,
		signal
	);
	expect(fresh.map((t) => t.id)).toEqual(['d', 'e']);
	const unknown = await mixNeighbours(
		'detour',
		{ ...seed, artist: '  ' },
		[],
		async () => {
			throw Error('A missing seed artist should not request matching songs.');
		},
		signal
	);
	expect(unknown).toEqual([]);
});

test('Near and far alternates both ends of the DN ranking, staying in phase across refills', async () => {
	const seed = song('seed');
	const songs = Array.from({ length: 20 }, (_, i) => song(String(i)));
	const find = async () => songs;
	const first = await mixNeighbours('contrast', seed, [], find, signal);
	expect(first.map((t) => t.id)).toEqual([
		'0',
		'19',
		'1',
		'18',
		'2',
		'17',
		'3',
		'16',
		'4',
		'15',
		'5',
		'14'
	]);
	const more = await mixNeighbours('contrast', seed, [seed, ...first], find, signal);
	expect(more.map((t) => t.id)).toEqual(['6', '13', '7', '12', '8', '11', '9', '10']);
	const afterOddBatch = await mixNeighbours('contrast', seed, [seed, songs[0]], find, signal);
	expect(afterOddBatch.slice(0, 3).map((t) => t.id)).toEqual(['19', '1', '18']);
	expect(await mixNeighbours('contrast', seed, [seed, ...songs], find, signal)).toEqual([]);
});
