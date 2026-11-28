import type { Session } from '../connection';
import { tr } from '../i18n';
import { offlineInventory, preferredOffline } from '../offline/media';
import type { PlayerTrack } from '../player';
import { validSnapshot, type SavedQueue } from './savedQueueModel';

type Summary = { id: string; name: string; count: number };
let storage: Promise<IDBDatabase> | undefined;
function database() {
	return (storage ??= new Promise<IDBDatabase>((resolve, reject) => {
		const req = indexedDB.open('otohari.device-queues', 1);
		req.onupgradeneeded = () => {
			req.result.createObjectStore('names');
			req.result.createObjectStore('contents');
		};
		req.onerror = () => reject(req.error);
		req.onsuccess = () => {
			const db = req.result;
			db.onversionchange = () => {
				db.close();
				storage = undefined;
			};
			resolve(db);
		};
	}).catch((error) => {
		storage = undefined;
		throw error;
	}));
}
function owner(session: Session) {
	if (!session.userId)
		throw Error(tr('Sign in to use saved queues.', 'キューを使うにはログインしてください。'));
	return [session.serverUrl.replace(/\/+$/, ''), session.userId];
}
function range(key: string[]) {
	return IDBKeyRange.bound(key, [...key, []]);
}
function result<T>(request: IDBRequest<T>): Promise<T> {
	return new Promise((resolve, reject) => {
		request.onsuccess = () => resolve(request.result);
		request.onerror = () => reject(request.error);
	});
}
function completed(tx: IDBTransaction) {
	return new Promise<void>((resolve, reject) => {
		tx.oncomplete = () => resolve();
		tx.onabort = () =>
			reject(
				tx.error ?? Error(tr('Could not change the saved queue.', 'キューを変更できませんでした。'))
			);
	});
}
function nameOf(name: string) {
	const value = name.trim();
	if (!value || value.length > 100)
		throw Error(
			tr('Enter a name of up to 100 characters.', '名前を100文字以内で入力してください。')
		);
	return value;
}
export async function listQueues(session: Session): Promise<Summary[]> {
	const key = owner(session),
		db = await database();
	const rows: Summary[] = await result(
		db.transaction('names').objectStore('names').getAll(range(key))
	);
	return rows.sort((a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
}
export async function createQueue(session: Session, queue: SavedQueue) {
	const name = nameOf(queue.name),
		key = [...owner(session), queue.id],
		db = await database();
	const tx = db.transaction(['contents', 'names'], 'readwrite');
	tx.objectStore('names').add({ id: queue.id, name, count: queue.snapshot.track_ids.length }, key);
	tx.objectStore('contents').add({ snapshot: queue.snapshot, tracks: queue.tracks }, key);
	await completed(tx);
}
export async function renameQueue(session: Session, id: string, name: string) {
	const value = nameOf(name),
		key = [...owner(session), id],
		db = await database();
	const tx = db.transaction('names', 'readwrite'),
		store = tx.objectStore('names'),
		req = store.get(key);
	req.onsuccess = () => {
		if (!req.result) {
			tx.abort();
			return;
		}
		store.put({ ...req.result, name: value }, key);
	};
	await completed(tx);
}
export async function removeQueue(session: Session, id: string) {
	const key = [...owner(session), id],
		db = await database(),
		tx = db.transaction(['names', 'contents'], 'readwrite');
	tx.objectStore('names').delete(key);
	tx.objectStore('contents').delete(key);
	await completed(tx);
}
export async function loadQueue(session: Session, id: string, signal: AbortSignal) {
	const key = [...owner(session), id],
		db = await database();
	const saved: Pick<SavedQueue, 'snapshot' | 'tracks'> | undefined = await result(
		db.transaction('contents').objectStore('contents').get(key)
	);
	if (!saved || !validSnapshot(saved.snapshot))
		throw Error(tr('This queue could not be opened.', 'このキューを開けませんでした。'));
	const offline = !navigator.onLine || (await preferredOffline(session));
	const available = offline
		? new Map([...(await offlineInventory(session)).byId].map(([k, v]) => [k, v.track]))
		: new Map(saved.tracks.map((t) => [t.id, t]));
	signal.throwIfAborted();
	const { track_ids, shuffle_order, cursor, position_ms, repeat } = saved.snapshot;
	const playbackOrder = shuffle_order ?? track_ids.map((_, i) => i);
	const entries = playbackOrder.map((index) => ({
		index,
		track: available.get(track_ids[index])
	}));
	const remaining = entries.filter(
		(e): e is { index: number; track: PlayerTrack } => e.track !== undefined
	);
	if (!remaining.length)
		throw Error(
			tr(
				'None of the saved tracks are available on this device.',
				'この端末で利用できる曲がありません。'
			)
		);
	const at = playbackOrder.indexOf(cursor);
	const first = entries.slice(at).find((e) => e.track) ?? remaining[remaining.length - 1];
	const index = remaining.findIndex((e) => e.index === first.index);
	const priority = new Set(saved.snapshot.up_next);
	const upNext = remaining.flatMap((entry, i) =>
		priority.has(entry.index) && i > index ? [i] : []
	);
	const ranks = new Map(
		remaining
			.map((e) => e.index)
			.sort((a, b) => a - b)
			.map((index, i) => [index, i])
	);
	return {
		tracks: remaining.map((e) => e.track),
		index,
		upNext,
		seconds: first.index === cursor ? position_ms / 1000 : 0,
		repeat,
		order: shuffle_order ? remaining.map((e) => ranks.get(e.index)!) : undefined,
		missing: entries.length - remaining.length
	};
}
