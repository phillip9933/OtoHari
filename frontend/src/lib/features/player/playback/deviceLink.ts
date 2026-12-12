import { get, writable } from 'svelte/store';
import type { components } from '../../../api/v3/openapi';

type Schemas = components['schemas'];
export type TransferQueue = Schemas['TransferQueue'];
export type LinkedDevice = Schemas['LinkedDevice'];
const localId = /^[a-zA-Z0-9_-]{1,128}$/;
const mbid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
export function transferMbid(value?: string | null) {
	return value && mbid.test(value) ? value : undefined;
}
const bytes = new TextEncoder();
const boundedText = (value: unknown, max: number) =>
	typeof value === 'string' && value.length <= max && bytes.encode(value).length <= max;
const matches = (value: unknown, pattern: RegExp) =>
	typeof value === 'string' && pattern.test(value);
const optionalId = (value: unknown, pattern: RegExp) =>
	value == null || value === '' || matches(value, pattern);

export function transferableQueue(value: unknown): value is TransferQueue {
	if (typeof value !== 'object' || value === null) return false;
	const q = value as TransferQueue;
	return (
		Array.isArray(q.tracks) &&
		q.tracks.length <= 2000 &&
		Number.isInteger(q.index) &&
		q.index >= 0 &&
		q.index < q.tracks.length &&
		typeof q.playing === 'boolean' &&
		Number.isSafeInteger(q.position_ms) &&
		q.position_ms >= 0 &&
		q.position_ms <= 604800000 &&
		q.tracks.every(
			(t) =>
				typeof t === 'object' &&
				t !== null &&
				matches(t.id, localId) &&
				optionalId(t.album_id, localId) &&
				optionalId(t.artist_id, localId) &&
				[t.artist_mbid, t.release_group_mbid, t.recording_mbid].every((id) =>
					optionalId(id, mbid)
				) &&
				[t.title, t.album, t.artist].every((s) => boundedText(s, 1024)) &&
				(t.format == null || boundedText(t.format, 64)) &&
				(t.duration == null ||
					(Number.isFinite(t.duration) && t.duration >= 0 && t.duration <= 604800)) &&
				[t.disc_number, t.track_number].every((n) => n == null || Number.isSafeInteger(n)) &&
				[
					t.replaygain_track_gain,
					t.replaygain_album_gain,
					t.replaygain_track_peak,
					t.replaygain_album_peak
				].every((n) => n == null || Number.isFinite(n))
		) &&
		bytes.encode(JSON.stringify(q)).length <= 700000
	);
}
type Action = Schemas['DeviceAction'];
export interface DeviceAdapter {
	scope: string;
	name: string;
	heartbeat(
		body: Schemas['DeviceHeartbeat'],
		signal: AbortSignal
	): Promise<Schemas['DeviceUpdate']>;
	command(body: Schemas['DeviceControlRequest'], signal: AbortSignal): Promise<void>;
	status(): { title?: string; playing: boolean; can_transfer: boolean };
	capture(): TransferQueue;
	restore(queue: TransferQueue): Promise<void>;
	playing(play: boolean): Promise<void>;
	skip(forward: boolean): Promise<void>;
}
type LinkState = {
	enabled: boolean;
	name: string;
	id: string;
	devices: LinkedDevice[];
	issue: string;
	working: boolean;
};
const initial: LinkState = {
	enabled: false,
	name: '',
	id: '',
	devices: [],
	issue: '',
	working: false
};
const state = writable(initial);
let adapter: DeviceAdapter | undefined;
let owner: AbortController | undefined;
let timer: ReturnType<typeof setTimeout> | undefined;
let polling = false;
let receipt: Schemas['DeviceReceipt'] | undefined;
let lastReceipt: Schemas['DeviceReceipt'] | undefined;
let requestRevision = 0;
const message = (e: unknown) =>
	e instanceof Error ? e.message : 'The player could not complete that action.';
const storageKey = (a: DeviceAdapter) => 'dn.device-control.v1.' + a.scope;
function patch(update: Partial<LinkState>) {
	state.update((s) => ({ ...s, ...update }));
}
function restart() {
	clearTimeout(timer);
	if (!document.hidden && !polling && owner && get(state).enabled) void poll();
}
async function poll() {
	const current = adapter,
		lifecycle = owner;
	if (document.hidden || !current || !lifecycle || polling || !get(state).enabled) return;
	polling = true;
	const { name, id } = get(state);
	try {
		const update = await current.heartbeat(
			{ id, name, ...current.status(), receipt },
			lifecycle.signal
		);
		if (lifecycle.signal.aborted) return;
		if (!Array.isArray(update?.devices))
			throw Error('Update your DN server to use player handoff.');
		receipt = undefined;
		patch({ devices: update.devices, issue: update.devices.find((d) => d.id === id)?.error ?? '' });
		const cmd = update.command;
		if (cmd) {
			if (cmd.id === lastReceipt?.id) receipt = lastReceipt;
			else {
				let result: Schemas['DeviceReceipt'] = { id: cmd.id };
				try {
					if (cmd.action === 'transfer') {
						if (cmd.queue != null) {
							if (!transferableQueue(cmd.queue))
								throw Error('The incoming playback queue is invalid or too large.');
							await current.restore(cmd.queue);
						} else {
							const queue = current.capture();
							if (!transferableQueue(queue))
								throw Error(
									'This player can transfer a fully loaded queue of up to 2,000 local DN tracks.'
								);
							await current.playing(false);
							result = { id: cmd.id, queue };
						}
					} else if (cmd.action === 'play' || cmd.action === 'pause')
						await current.playing(cmd.action === 'play');
					else await current.skip(cmd.action === 'next');
				} catch (error) {
					result = { id: cmd.id, error: message(error).slice(0, 180) };
				}
				if (lifecycle.signal.aborted) return;
				receipt = lastReceipt = result;
			}
		}
	} catch (error) {
		if (!lifecycle.signal.aborted) patch({ devices: [], issue: message(error) });
	} finally {
		if (!lifecycle.signal.aborted) {
			polling = false;
			const { issue } = get(state);
			if (!document.hidden) timer = setTimeout(() => void poll(), receipt ? 0 : issue ? 12_000 : 2_000);
		}
	}
}
function stop() {
	clearTimeout(timer);
	owner?.abort();
	owner = undefined;
	polling = false;
	receipt = lastReceipt = undefined;
	requestRevision++;
}
function withdraw() {
	const a = adapter,
		s = get(state);
	if (a && s.enabled && s.id) {
		void a
			.heartbeat(
				{ id: s.id, name: s.name, playing: false, can_transfer: false, disconnect: true },
				AbortSignal.timeout(3000)
			)
			.catch(() => {});
	}
}
function savePreference(current: DeviceAdapter, enabled: boolean, name: string) {
	try {
		localStorage.setItem(storageKey(current), JSON.stringify({ enabled, name }));
		return true;
	} catch {
		return false;
	}
}
function setEnabled(enabled: boolean) {
	if (!adapter) return;
	const saved = savePreference(adapter, enabled, get(state).name);
	// A failed write must never prevent disconnecting an active player.
	if (enabled && !saved) {
		patch({ issue: 'Could not save the handoff setting on this device.' });
		return;
	}
	if (!enabled) withdraw();
	stop();
	patch({
		enabled,
		devices: [],
		issue: saved ? '' : 'Handoff is off for this session. The change could not be saved.',
		working: false
	});
	if (enabled) {
		owner = new AbortController();
		restart();
	}
}
function setName(value: string) {
	if (!adapter) return;
	const name = value.trim().slice(0, 60) || adapter.name;
	if (name === get(state).name) return;
	if (!savePreference(adapter, get(state).enabled, name)) {
		patch({ issue: 'Could not save this player name.' });
		return;
	}
	patch({ name, issue: '' });
	restart();
}
async function control(target: string, action: Action, destination?: string) {
	const a = adapter,
		lifecycle = owner;
	if (!a || !lifecycle || get(state).working) return;
	const revision = ++requestRevision;
	patch({ working: true, issue: '' });
	try {
		await a.command({ id: crypto.randomUUID(), target, action, destination }, lifecycle.signal);
		if (!lifecycle.signal.aborted) restart();
	} catch (error) {
		if (!lifecycle.signal.aborted) patch({ issue: message(error) });
	} finally {
		if (revision === requestRevision) patch({ working: false });
	}
}
export const deviceLink = {
	subscribe: state.subscribe,
	setEnabled,
	setName,
	control,
	refresh: restart
};
export function connectDeviceLink(next: DeviceAdapter) {
	stop();
	adapter = next;
	let saved: Partial<Pick<LinkState, 'name' | 'enabled'>> = {};
	try {
		saved = JSON.parse(localStorage.getItem(storageKey(next)) || '{}') ?? {};
	} catch {
		/* Use a new preference. */
	}
	// A tab has its own endpoint, including when two tabs share the same signed-in account.
	const id = crypto.randomUUID();
	state.set({
		...initial,
		id,
		name: typeof saved.name === 'string' && saved.name.trim() ? saved.name : next.name,
		enabled: saved.enabled === true
	});
	if (saved.enabled === true) {
		owner = new AbortController();
		restart();
	}
	window.addEventListener('online', restart);
	document.addEventListener('visibilitychange', restart);
	return () => {
		window.removeEventListener('online', restart);
		document.removeEventListener('visibilitychange', restart);
		if (adapter === next) {
			withdraw();
			stop();
			adapter = undefined;
			state.set(initial);
		}
	};
}
