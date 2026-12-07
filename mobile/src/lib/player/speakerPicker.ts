import { nativeOutput, type OutputDevice } from './native';

export type Speaker = OutputDevice & { kind: 'cast' | 'network' };
export type HiddenSpeaker = Pick<Speaker, 'key' | 'name' | 'kind' | 'sonos'>;

const storageKey = 'otohari.hidden-speakers.v1';
let hidden: HiddenSpeaker[] | undefined;

export function hiddenSpeakers() {
	if (hidden) return hidden;
	try {
		const saved: unknown = JSON.parse(localStorage.getItem(storageKey) ?? '[]');
		if (Array.isArray(saved))
			hidden = saved.filter(
				(s): s is HiddenSpeaker =>
					s &&
					typeof s.key === 'string' &&
					typeof s.name === 'string' &&
					(s.kind === 'cast' || s.kind === 'network')
			);
	} catch {
		// Keep the in-memory choices if local storage is unavailable.
	}
	return hidden ?? [];
}
export function setHiddenSpeakers(speakers: HiddenSpeaker[]) {
	hidden = speakers;
	try {
		localStorage.setItem(storageKey, JSON.stringify(speakers));
	} catch {
		// The choices still apply for this app session.
	}
}

// The two entry points may open in quick succession. Join any ongoing native scan.
const pending: Partial<Record<Speaker['kind'], Promise<Speaker[]>>> = {};
export function scanSpeakers(kind: Speaker['kind']): Promise<Speaker[]> {
	return (pending[kind] ??= (
		kind === 'cast' ? nativeOutput.findCastOutputs() : nativeOutput.findOutputs()
	)
		.then(({ devices }) => devices.map((device) => ({ ...device, kind })))
		.finally(() => {
			delete pending[kind];
		}));
}
