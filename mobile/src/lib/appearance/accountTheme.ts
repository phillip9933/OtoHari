import { writable } from 'svelte/store';
import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { accountId } from '../boards/layout';
import { getJson, putJson, type Session } from '../connection';
import { tr } from '../i18n';
import {
	applyTheme,
	hasDeviceTheme,
	isMode,
	readTheme,
	restoreTheme,
	savedCustom,
	type Theme,
	type Selection
} from './theme';
import type { TrackPopularityFlames } from '../catalog/trackPopularity';

type Appearance = components['schemas']['MyAppearance'] & {
	track_popularity_flames?: TrackPopularityFlames;
};
const endpoint = '/api/v3/me/appearance';
export function readAccountAppearance(session: Session, signal?: AbortSignal) {
	return getJson<Appearance>(session, endpoint, signal);
}
export type ThemeCopy = 'custom' | 'profile';
type AccountTheme = {
	session: Session;
	selection: Selection;
	custom: Theme | null;
	profile: Theme | null;
	ready: boolean;
	appearance?: Appearance;
	error: string;
	saving: boolean;
};
const store = writable<AccountTheme | null>(null);
export const accountTheme = { subscribe: store.subscribe };
let current: AccountTheme | null = null;
let key = '';
let revision = 0;
function publish(value: AccountTheme | null) {
	current = value;
	store.set(value);
}
function present(error: unknown) {
	return error instanceof Error
		? error.message
		: tr('Could not load DN appearance settings.', 'DNの外観設定を読み込めませんでした。');
}

function readSelection(json: string | null): Selection | undefined {
	if (!json) return;
	const value = JSON.parse(json);
	if (isMode(value?.mode)) return { mode: value.mode };
	if (value?.mode === 'custom')
		return { mode: 'custom', theme: readTheme(JSON.stringify(value.theme)) };
}

function rememberDeviceTheme(selection: Selection) {
	localStorage.setItem(key + '.device', JSON.stringify(selection));
	localStorage.setItem(key, 'device');
}

export async function refreshAccountTheme() {
	const account = current;
	if (!account || account.saving) return;
	const call = ++revision;
	try {
		const appearance = await readAccountAppearance(account.session);
		if (revision === call && current) publish({ ...current, appearance, error: '' });
	} catch (cause) {
		if (revision === call && current) publish({ ...current, error: present(cause) });
	}
}

export function watchAccountTheme(session: Session | null) {
	key = '';
	const device = restoreTheme();
	applyTheme(device);
	const epoch = ++revision;
	const custom = savedCustom();
	publish(
		session
			? {
					session,
					selection: device,
					custom,
					profile: null,
					ready: false,
					error: '',
					saving: false
				}
			: null
	);
	if (!session) return;
	void accountId(session)
		.then((owner) => {
			if (epoch !== revision || !current) return;
			key = 'dn.mobile.account-theme.' + JSON.stringify([session.serverUrl, owner]);
			let selection = device;
			let localCustom = custom;
			let profile: Theme | null = null;
			try {
				const stored = localStorage.getItem(key);
				const cached = localStorage.getItem(key + '.last');
				const followed = stored ? stored === 'account' : !hasDeviceTheme();
				// Preserve the previously displayed palette once for listeners who followed DN.
				selection =
					followed && isMode(cached)
						? { mode: cached }
						: (readSelection(localStorage.getItem(key + '.device')) ?? device);
				const storedCustom = localStorage.getItem(key + '.custom');
				if (storedCustom) localCustom = readTheme(storedCustom);
				const storedProfile = localStorage.getItem(key + '.profile');
				if (storedProfile) profile = readTheme(storedProfile);
				if (followed && isMode(cached)) rememberDeviceTheme(selection);
			} catch {
				// Use the available local palette when browser storage is unavailable or invalid.
			}
			publish({ ...current, selection, custom: localCustom, profile, ready: true });
			applyTheme(selection);
			void refreshAccountTheme();
		})
		.catch((cause) => {
			if (current?.session === session) publish({ ...current, error: present(cause) });
		});
	const refresh = () => {
		if (current?.ready && !document.hidden && navigator.onLine) void refreshAccountTheme();
	};
	window.addEventListener('online', refresh);
	document.addEventListener('visibilitychange', refresh);
	return () => {
		revision++;
		key = '';
		publish(null);
		window.removeEventListener('online', refresh);
		document.removeEventListener('visibilitychange', refresh);
	};
}

export async function choosePopularityFlames(mode: string) {
	const account = current;
	if (!account?.appearance?.track_popularity_flames || !key || account.saving) return;
	if (mode !== 'off' && mode !== 'standouts' && mode !== 'all') return;
	const call = ++revision;
	publish({ ...account, saving: true, error: '' });
	try {
		const appearance = await putJson<Appearance>(account.session, endpoint, {
			track_popularity_flames: mode
		});
		if (revision === call && current) publish({ ...current, appearance, saving: false, error: '' });
	} catch (cause) {
		if (revision === call && current) publish({ ...current, saving: false, error: present(cause) });
	}
}

export function chooseDeviceTheme(selection: Selection, copy?: ThemeCopy) {
	if (!current?.ready || !key) return;
	const next = { ...current, selection };
	if (copy && selection.mode === 'custom') {
		localStorage.setItem(key + '.' + copy, JSON.stringify(selection.theme));
		next[copy] = selection.theme;
	}
	rememberDeviceTheme(selection);
	applyTheme(selection);
	publish(next);
}
