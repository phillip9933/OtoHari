import { SvelteSet } from 'svelte/reactivity';
import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
import { getJson, type Session } from '../connection';
import { tr, uiText } from '../i18n';
import { path } from './catalog';

type Schema = components['schemas'];

function regionName(code?: string | null) {
	if (!code || !/^[A-Z]{2}$/.test(code)) return;
	return typeof Intl.DisplayNames === 'function'
		? new Intl.DisplayNames(document.documentElement.lang || undefined, {
				type: 'region',
				fallback: 'code'
			}).of(code)
		: code;
}

export function artistProfile(
	input: () => {
		session: Session;
		mbid?: string | null;
		disambiguation?: string | null;
		typeInfo?: string | null;
	}
) {
	let info = $state.raw<Schema['ArtistInfo']>();
	let biography = $state('');
	const tags = $derived([...new SvelteSet(info?.tags?.map((tag) => tag.trim()).filter(Boolean))]);
	const identity = $derived.by(() => {
		const artist = input();
		const description = info?.disambiguation?.trim() || artist.disambiguation?.trim();
		const kind = info?.type || artist.typeInfo;
		const label =
			kind === 'Group' ? tr('Band', 'バンド') : kind === 'Person' ? uiText('Artist') : kind;
		const begin = info?.life_span?.begin?.match(/^\d{4}/)?.[0];
		const end = info?.life_span?.end?.match(/^\d{4}/)?.[0];
		const years = begin && end ? begin + '–' + end : undefined;
		return [description, label, regionName(info?.country), years].filter(Boolean).join(' · ');
	});

	$effect(() => {
		const { session, mbid } = input();
		info = undefined;
		biography = '';
		if (!mbid) return;
		const request = new AbortController();
		const { signal } = request;
		const params = { artist_mbid: mbid };
		// Optional metadata should never block playable content on older or offline servers.
		void getJson<Schema['ArtistInfo']>(
			session,
			path('/api/v3/artists/{artist_mbid}', params),
			signal
		)
			.then((result) => {
				if (!signal.aborted) info = result;
			})
			.catch(() => {});
		void getJson<Schema['ArtistExtendedInfo']>(
			session,
			path('/api/v3/artists/{artist_mbid}/extended', params),
			signal
		)
			.then((result) => {
				if (!signal.aborted) biography = result.description?.trim() ?? '';
			})
			.catch(() => {});
		return () => request.abort();
	});

	return {
		get biography() {
			return biography;
		},
		get identity() {
			return identity;
		},
		get tags() {
			return tags;
		}
	};
}
