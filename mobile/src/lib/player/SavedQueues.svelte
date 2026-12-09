<script lang="ts">
	import { onDestroy, type Snippet } from 'svelte';
	import type { Session } from '../connection';
	import { ListVideo, Pencil, Trash2 } from '@lucide/svelte';
	import { tr, uiText } from '../i18n';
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
		partial = $state.raw<{ queue: Summary; contents: Prepared }>();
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
		if (s.aborted) return;
		list = next;
	}
	function open() {
		shown = true;
		void run(refresh);
	}
	async function restore(a: Session, s: AbortSignal, queue: Summary, q: Prepared) {
		if (s.aborted) return;
		await player.restoreNamedQueue(
			q.tracks,
			q.index,
			q.seconds,
			q.repeat,
			q.order,
			a,
			s,
			q.upNext,
			{ id: queue.id, name: queue.name }
		);
		if (s.aborted) return;
		close();
	}
	function save(event: SubmitEvent) {
		event.preventDefault();
		void run(async (a, s) => {
			if (editing) {
				const id = editing.id;
				await renameQueue(a, id, name);
				player.updateQueueName(id, name.trim());
			} else {
				const revision = player.queueRevision();
				const state = await player.namedQueueState();
				if (s.aborted) return;
				const draft = await makeSavedQueue(a, state, name, s);
				if (s.aborted) return;
				await createQueue(a, draft);
				player.nameQueue({ id: draft.id, name: draft.name }, revision);
			}
			if (s.aborted) return;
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
				{tr('Unavailable tracks will be skipped', '利用できない曲をスキップします')} ({partial
					.contents.missing})
			</p>
			<div class="confirm">
				<button class="secondary" disabled={busy} onclick={() => (partial = undefined)}
					>{uiText('Cancel')}</button
				>
				<button
					class="primary"
					disabled={busy}
					onclick={() => {
						const pending = partial;
						if (pending) void run((a, s) => restore(a, s, pending.queue, pending.contents));
					}}>{tr('Restore available tracks', '利用できる曲を復元')}</button
				>
			</div>
		{:else if deleting}
			<p>{tr('Delete saved queue?', '保存済みキューを削除しますか？')} {deleting.name}</p>
			<div class="confirm">
				<button class="secondary" disabled={busy} onclick={() => (deleting = undefined)}
					>{uiText('Cancel')}</button
				>
				<button
					class="secondary remove"
					disabled={busy}
					onclick={() => {
						const id = deleting?.id;
						if (id)
							void run(async (a, s) => {
								await removeQueue(a, id);
								player.updateQueueName(id);
								if (s.aborted) return;
								deleting = undefined;
								await refresh(a, s);
							});
					}}>{uiText('Delete')}</button
				>
			</div>
		{:else}
			<form onsubmit={save}>
				<label
					>{editing ? tr('New queue name', '新しいキュー名') : tr('Queue name', 'キュー名')}<input
						maxlength="100"
						bind:value={name}
						disabled={busy}
					/></label
				>
				<button class="secondary" disabled={busy || !name.trim()}
					>{editing
						? tr('Save name', '名前を保存')
						: tr('Save current queue', '現在のキューを保存')}</button
				>
				{#if editing}<button
						type="button"
						class="secondary"
						disabled={busy}
						onclick={() => {
							editing = undefined;
							name = '';
						}}>{tr('Cancel', 'キャンセル')}</button
					>{/if}
			</form>
			{#if !editing}
				<ul class="saved-queues" aria-label={tr('Saved queues', '保存済みキュー')}>
					{#each list as q (q.id)}
						<li>
							<div class="saved-row">
								<div class="queue-name">
									<strong>{q.name}</strong>
									<small
										>{q.count.toLocaleString()} {uiText(q.count === 1 ? 'track' : 'tracks')}</small
									>
								</div>
								<button
									class="secondary"
									disabled={busy}
									aria-label={tr('Load queue', 'キューを読み込む') + ' · ' + q.name}
									onclick={() =>
										run(async (a, s) => {
											const next = await loadQueue(a, q.id, s);
											if (s.aborted) return;
											if (next.missing) partial = { queue: q, contents: next };
											else await restore(a, s, q, next);
										})}>{tr('Load', '読み込む')}</button
								>
								<button
									class="icon-button"
									disabled={busy}
									aria-label={tr('Rename', '名前を変更') + ' ' + q.name}
									title={uiText('Rename')}
									onclick={() => {
										editing = q;
										name = q.name;
									}}><Pencil size={16} aria-hidden="true" /></button
								>
								<button
									class="icon-button remove"
									disabled={busy}
									aria-label={tr('Delete', '削除') + ' ' + q.name}
									title={uiText('Delete')}
									onclick={() => (deleting = q)}><Trash2 size={16} aria-hidden="true" /></button
								>
							</div>
						</li>
					{/each}
				</ul>
				{#if !list.length && !busy}<p>
						{tr('No saved queues yet.', '保存済みキューはありません。')}
					</p>{/if}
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
	.saved-queues {
		padding: 0 0 1rem;
		list-style: none;
	}
	.saved-row {
		display: flex;
		align-items: center;
		flex-wrap: wrap;
		gap: 0.35rem;
		padding-block: 0.6rem;
		border-bottom: 1px solid var(--line);
	}
	.queue-name {
		flex: 1 1 5rem;
		min-width: 0;
		overflow-wrap: anywhere;
	}
	.queue-name small {
		display: block;
		color: var(--muted);
	}
	.saved-row button {
		min-height: 44px;
	}
	.saved-row .icon-button {
		min-width: 44px;
	}
	.remove {
		color: var(--danger, #ff8378);
	}
	.confirm {
		display: flex;
		flex-wrap: wrap;
		gap: 0.5rem;
		margin-bottom: 1rem;
	}
</style>
