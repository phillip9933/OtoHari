<script lang="ts">
	import { onDestroy, type Snippet } from 'svelte';
	import type { Session } from '../connection';
	import { ListVideo } from '@lucide/svelte';
	import { tr } from '../i18n';
	import { player } from '../player';
	import { makeSavedQueue } from './savedQueueCapture';
	import { listQueues, createQueue, renameQueue, removeQueue, loadQueue } from './deviceQueues';
	import PlayerSheet from './PlayerSheet.svelte';
	let { session, trigger }: { session: Session; trigger?: Snippet<[() => void]> } = $props();
	let shown = $state(false),
		busy = $state(false),
		name = $state(''),
		note = $state('');
	type Summary = Awaited<ReturnType<typeof listQueues>>[number];
	type Prepared = Awaited<ReturnType<typeof loadQueue>>;
	let list = $state.raw<Summary[]>([]),
		editing = $state<Summary>(),
		deleting = $state<Summary>(),
		partial = $state.raw<Prepared>();
	let controller = new AbortController();
	onDestroy(() => controller.abort());
	function close() {
		controller.abort();
		controller = new AbortController();
		shown = busy = false;
		editing = deleting = partial = undefined;
		list = [];
		name = note = '';
	}
	async function run(work: (a: Session, s: AbortSignal) => Promise<void>) {
		if (busy) return;
		const signal = controller.signal;
		busy = true;
		note = '';
		try {
			await work(session, signal);
		} catch (e) {
			if (!signal.aborted) note = e instanceof Error ? e.message : String(e);
		} finally {
			if (!signal.aborted) busy = false;
		}
	}
	async function refresh(a: Session, s: AbortSignal) {
		const next = await listQueues(a);
		s.throwIfAborted();
		list = next;
	}
	function open() {
		shown = true;
		void run(refresh);
	}
	async function restore(a: Session, s: AbortSignal, q: Prepared) {
		s.throwIfAborted();
		await player.restoreNamedQueue(q.tracks, q.index, q.seconds, q.repeat, q.order, a, s, q.upNext);
		s.throwIfAborted();
		close();
	}
	function save(event: SubmitEvent) {
		event.preventDefault();
		void run(async (a, s) => {
			if (editing) await renameQueue(a, editing.id, name);
			else {
				const state = await player.namedQueueState();
				s.throwIfAborted();
				const draft = await makeSavedQueue(a, state, name, s);
				s.throwIfAborted();
				await createQueue(a, draft);
			}
			s.throwIfAborted();
			editing = undefined;
			name = '';
			await refresh(a, s);
		});
	}
</script>

{#if trigger}
	{@render trigger(open)}
{:else}
	<button class="secondary" onclick={open}
		><ListVideo size={18} aria-hidden="true" />{tr('Saved queues', '保存済みキュー')}</button
	>
{/if}
{#if shown}
	<PlayerSheet title={tr('Saved queues', '保存済みキュー')} onclose={close}>
		<p>{tr('Saved on this device', 'この端末に保存済み')}</p>
		{#if note}<p role="alert">{note}</p>{/if}
		{#if partial}
			<p>
				{tr('Unavailable tracks will be skipped', '利用できない曲をスキップします')} ({partial.missing})
			</p>
			<button disabled={busy} onclick={() => run((a, s) => restore(a, s, partial!))}
				>{tr('Restore available tracks', '利用できる曲を復元')}</button
			>
			<button disabled={busy} onclick={() => (partial = undefined)}
				>{tr('Cancel', 'キャンセル')}</button
			>
		{:else if deleting}
			<p>{tr('Delete saved queue?', '保存済みキューを削除しますか？')} {deleting.name}</p>
			<button
				disabled={busy}
				onclick={() =>
					run(async (a, s) => {
						await removeQueue(a, deleting!.id);
						s.throwIfAborted();
						deleting = undefined;
						await refresh(a, s);
					})}>{tr('Delete', '削除')}</button
			>
			<button disabled={busy} onclick={() => (deleting = undefined)}
				>{tr('Cancel', 'キャンセル')}</button
			>
		{:else}
			<form onsubmit={save}>
				<label
					>{editing ? tr('New queue name', '新しいキュー名') : tr('Queue name', 'キュー名')}<input
						maxlength="100"
						bind:value={name}
						disabled={busy}
					/></label
				>
				<button disabled={busy || !name.trim()}
					>{editing
						? tr('Save name', '名前を保存')
						: tr('Save current queue', '現在のキューを保存')}</button
				>
				{#if editing}<button
						type="button"
						disabled={busy}
						onclick={() => {
							editing = undefined;
							name = '';
						}}>{tr('Cancel', 'キャンセル')}</button
					>{/if}
			</form>
			{#if !editing}
				{#each list as q (q.id)}
					<div class="saved-row">
						<button
							disabled={busy}
							onclick={() =>
								run(async (a, s) => {
									const next = await loadQueue(a, q.id, s);
									s.throwIfAborted();
									if (next.missing) partial = next;
									else await restore(a, s, next);
								})}>{q.name} <small>({q.count})</small></button
						>
						<button
							disabled={busy}
							aria-label={tr('Rename', '名前を変更') + ' ' + q.name}
							onclick={() => {
								editing = q;
								name = q.name;
							}}>{tr('Rename', '名前を変更')}</button
						>
						<button
							disabled={busy}
							aria-label={tr('Delete', '削除') + ' ' + q.name}
							onclick={() => (deleting = q)}>{tr('Delete', '削除')}</button
						>
					</div>
				{:else}
					{#if !busy}<p>{tr('No saved queues yet.', '保存済みキューはありません。')}</p>{/if}
				{/each}
			{/if}
		{/if}
	</PlayerSheet>
{/if}

<style>
	form,
	label {
		display: grid;
		gap: 0.4rem;
	}
	form {
		margin-block-end: 1rem;
	}
	.saved-row {
		display: flex;
		align-items: center;
		gap: 0.5rem;
		margin-block: 0.5rem;
	}
	.saved-row button:first-child {
		flex: 1;
		text-align: start;
		overflow-wrap: anywhere;
	}
</style>
