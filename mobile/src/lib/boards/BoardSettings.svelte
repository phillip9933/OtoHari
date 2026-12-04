<script lang="ts">
	import { tr, uiText } from '../i18n';
	import { knownStockDiscover } from '../catalog/discoverVersion';
	import { prepareBoardLayout } from './sectionVisibility';
	import { onMount } from 'svelte';
	import type { Session } from '../connection';
	import { saveCollectionEdits, type CollectionEdits } from '../catalog/browsePreferences';
	import {
		accountId,
		loadLayout,
		saveLayout,
		savedSections,
		type Board,
		type PlayerLayoutTarget,
		type Section
	} from './layout';
	import type { FilterSection } from './filteredSections';
	import PlayerComposer from '../player/PlayerComposer.svelte';
	import { openPlayerDraft, type PlayerDraft } from '../player/playerDraft';
	import LayoutEditor from './LayoutEditor.svelte';
	let {
		board,
		session,
		onback
	}: { board: Board | 'player'; session: Session; onback: () => void } = $props();
	let target = $state<PlayerLayoutTarget>('player');
	let stock = $state(false);
	let needsStarter = $state(false);
	let filters = $state<FilterSection[]>([]);
	let recovery = $state.raw<PlayerDraft>();
	let owner = $state(''),
		sections = $state<Section[]>([]),
		error = $state('');
	const listener = $derived(session.userId ? session : { ...session, userId: owner });
	async function read(useStarter = false) {
		error = '';
		needsStarter = false;
		try {
			const id = await accountId(session);
			if (board === 'home' || board === 'discover') {
				stock = await prepareBoardLayout(session, id, board).catch(() =>
					knownStockDiscover(session.serverUrl)
				);
			}
			owner = id;
			if (board !== 'player') filters = savedSections(session.serverUrl, owner);
			sections = loadLayout(session.serverUrl, owner, board === 'player' ? target : board);
			if (board === 'player')
				recovery = await openPlayerDraft(session.serverUrl, owner, target, sections, useStarter);
		} catch (cause) {
			needsStarter =
				board === 'player' &&
				cause instanceof Error &&
				cause.message === 'This layout has more items than the player grid can hold.';
			error = needsStarter
				? tr(
						'This saved layout has more than 300 items. Open the starter grid to design a replacement. Your saved player stays active until you save.',
						'保存したレイアウトには300個を超える項目があります。新しいグリッドを保存するまで、現在のプレーヤーはそのまま使えます。'
					)
				: 'Could not load this layout.';
		}
	}
	function switchLayout(next: PlayerLayoutTarget) {
		recovery = undefined;
		target = next;
		void read();
	}
	function persist(items: Section[], custom?: FilterSection[]) {
		saveLayout(
			session.serverUrl,
			owner,
			board === 'player' ? target : board,
			items,
			custom ? { before: filters, after: custom } : undefined
		);
	}
	function save(items: Section[], custom?: FilterSection[], pages?: CollectionEdits) {
		if (pages) saveCollectionEdits(listener, pages, () => persist(items, custom));
		else persist(items, custom);
		onback();
	}
	onMount(() => {
		void read();
	});
</script>

{#if error}<p role="alert">{error}</p>
	<button class="text-button" onclick={() => read(needsStarter)}
		>{needsStarter ? tr('Use starter grid', '新しいグリッドで開始') : uiText('Try again')}</button
	><button class="text-button" onclick={onback}>{uiText('Back')}</button>
{:else if board === 'player' && recovery}
	<PlayerComposer presetScope={JSON.stringify([session.serverUrl, owner, target])} {target} {recovery} {onback} onswitch={switchLayout} onsave={persist} />
{:else if board !== 'player' && owner}
	<LayoutEditor {board} {stock} session={listener} {sections} {filters} {onback} onsave={save} />
{:else}<p role="status">{uiText('Loading layout…')}</p>{/if}
