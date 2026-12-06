<script lang="ts">
	import { Capacitor } from '@capacitor/core';
	import { tr, uiText } from '../i18n';
	import type { components } from '../../../../frontend/src/lib/api/v3/openapi';
	import { getJson, type Session } from '../connection';
	import { path } from '../catalog/catalog';
	import { playlists } from '../catalog/playlists';
	import { rememberedPlaylistNames } from '../catalog/playlistOffline';
	import { filterPin } from './collectionPins';
	import { savedSections } from '../boards/layout';
	import InlineChoice from '../controls/InlineChoice.svelte';
	import PlayerSheet from '../player/PlayerSheet.svelte';
	import { Check } from '@lucide/svelte';
	import { playlistId, type OfflineOptions, type OfflinePin } from './tracks';
	let {
		session,
		options,
		online,
		onpins
	}: {
		session: Session;
		options: OfflineOptions;
		online: boolean;
		onpins: (pins: OfflinePin[]) => Promise<void>;
	} = $props();
	let kind = $state<OfflinePin['kind']>('playlist'),
		query = $state(''),
		choosing = $state(false),
		draft = $state.raw<OfflinePin>();
	let candidates = $state.raw<OfflinePin[]>([]),
		loading = $state(false),
		error = $state('');
	function stored(): OfflinePin[] {
		const list: OfflinePin[] = [...(options.offlinePins ?? [])];
		const legacy = options.autoDownload;
		if (legacy === 'recent' || legacy === 'favorites')
			list.unshift({
				kind: legacy,
				id: legacy,
				name: legacy === 'recent' ? 'Recently added songs' : 'Favorite songs'
			});
		const id = playlistId(legacy);
		if (id)
			list.unshift({
				kind: 'playlist',
				id,
				name:
					rememberedPlaylistNames(session).find((p) => p.id === id)?.name ?? 'Selected DN playlist'
			});
		return list;
	}
	const pins = $derived(stored());
	const same = (a: OfflinePin, b: OfflinePin) => a.kind === b.kind && a.id === b.id;
	$effect(() => {
		const selected = kind,
			text = selected === 'artist' ? query.trim() : '',
			owner = session;
		if (!choosing) return;
		const abort = new AbortController();
		candidates = [];
		error = '';
		loading = false;
		if (selected === 'filter')
			candidates = savedSections(owner.serverUrl, owner.userId ?? '').map(filterPin);
		else if (selected === 'recent' || selected === 'favorites')
			candidates = [
				{
					kind: selected,
					id: selected,
					name: selected === 'recent' ? 'Recently added songs' : 'Favorite songs'
				}
			];
		else if (selected === 'playlist' || selected === 'artist') {
			if (selected === 'playlist')
				candidates = rememberedPlaylistNames(owner).map((p) => ({ ...p, kind: 'playlist' }));
			if (online) {
				loading = true;
				const timer = setTimeout(
					async () => {
						try {
							const items =
								selected === 'playlist'
									? await playlists(owner, abort.signal)
									: (
											await getJson<components['schemas']['ArtistPage']>(
												owner,
												path(
													'/api/v3/library/artists',
													{},
													{ q: text || undefined, sort: 'name', order: 'asc', limit: 30 }
												),
												abort.signal
											)
										).items;
							if (!abort.signal.aborted)
								candidates = items.map((p) => ({ kind: selected, id: p.id, name: p.name }));
						} catch {
							if (!abort.signal.aborted) error = 'Could not load collections from DN.';
						} finally {
							if (!abort.signal.aborted) loading = false;
						}
					},
					selected === 'artist' && text ? 250 : 0
				);
				return () => {
					clearTimeout(timer);
					abort.abort();
				};
			}
		}
		return () => abort.abort();
	});
	const listed = $derived(
		candidates.filter(
			(item) =>
				!pins.some((pin) => same(pin, item)) &&
				(kind === 'artist' ||
					item.name.toLocaleLowerCase().includes(query.trim().toLocaleLowerCase()))
		)
	);
	function close() {
		choosing = false;
		query = '';
		draft = undefined;
	}
	async function save() {
		const pin = draft;
		if (!pin || pins.some((item) => same(item, pin))) return;
		close();
		await onpins([...pins, pin]);
	}
</script>

{#each pins as pin (pin.kind + '/' + pin.id)}
	<div class="pin">
		<span
			>{pin.name}<small
				>{{
					playlist: 'DN playlist',
					artist: 'Artist',
					filter: 'Saved library filter',
					recent: 'Latest 25 songs',
					favorites: 'Latest 25 favorites'
				}[pin.kind]}</small
			></span
		>
		<button
			class="text-button"
			aria-label={tr(`Stop keeping ${pin.name} offline`, `${pin.name} の自動保存を停止`)}
			onclick={() => onpins(pins.filter((p) => !same(p, pin)))}
			>{tr('Stop keeping offline', '自動保存を停止')}</button
		>
	</div>
{/each}
<button id="keep-collection-offline" class="secondary" onclick={() => (choosing = true)}>
	{tr('Keep a collection offline', 'コレクションをオフラインで保存')}
</button>
{#if choosing}
	<PlayerSheet title={uiText('Keep a collection offline')} onclose={close}>
		<div class="picker">
			<label>
				{uiText('Collection type')}
				<InlineChoice selected={kind}>
					<select
						bind:value={kind}
						onchange={() => {
							query = '';
							draft = undefined;
						}}
					>
						<option value="playlist">{uiText('DN playlist')}</option>
						<option value="artist">{uiText('Artist')}</option>
						<option value="filter">{uiText('Saved library filter')}</option>
						<option value="recent">{uiText('Recently added songs')}</option>
						<option value="favorites">{uiText('Favorite songs')}</option>
					</select>
				</InlineChoice>
			</label>
			{#if kind === 'playlist' || kind === 'artist' || kind === 'filter'}
				<label>
					{uiText(kind === 'artist' ? 'Find an artist' : 'Search collections')}
					<input type="search" bind:value={query} />
				</label>
			{/if}
			{#if loading}<p role="status">{uiText('Loading collections…')}</p>{/if}
			{#if error}<p role="status">{error}</p>{/if}
			<div class="settings-list" data-surface="panel">
				{#each listed as item (item.id)}
					{@const picked = !!draft && same(draft, item)}
					<button class="settings-entry" aria-pressed={picked} onclick={() => (draft = item)}>
						<span>{item.name}</span>{#if picked}<Check size={18} aria-hidden="true" />{/if}
					</button>
				{/each}
			</div>
			{#if !listed.length && !loading && !error}
				<p>
					{!query && kind === 'filter'
						? uiText('No more saved library filters. Create one in Library customization.')
						: uiText('No matching collections.')}
				</p>
			{/if}
		</div>
		{#snippet footer()}
			<button class="secondary" onclick={close}>{uiText('Cancel')}</button>
			<button class="primary" disabled={!draft} onclick={save}>{uiText('Save')}</button>
		{/snippet}
	</PlayerSheet>
{/if}
<p>
	{Capacitor.getPlatform() === 'ios'
		? tr(
				'Your iPhone checks these collections when you return to the app on an allowed network. Shared songs use one copy. Removing a collection deletes its automatic downloads unless another collection still needs them.',
				'許可されたネットワークでアプリに戻るとコレクションを更新します。自動保存を停止すると、他のコレクションでも使用している曲を除き、自動ダウンロードが削除されます。'
			)
		: tr(
				'Android checks these collections about every six hours on allowed networks. Shared songs use one copy. Removing a collection deletes its automatic downloads unless another collection still needs them.',
				'Android は許可されたネットワークで約6時間ごとに更新します。自動保存を停止すると、他のコレクションでも使用している曲を除き、自動ダウンロードが削除されます。'
			)}
</p>

<style>
	.picker,
	.picker label {
		display: grid;
		gap: 0.55rem;
		min-width: 0;
	}
	.picker .settings-list:empty {
		display: none;
	}
	.picker button[aria-pressed='true'] {
		color: var(--dn-action);
		background: var(--raised);
	}
	.pin {
		display: flex;
		justify-content: space-between;
		align-items: center;
		gap: 0.75rem;
	}
	.pin small {
		display: block;
		color: var(--muted);
	}
</style>
