<script lang="ts">
	import { onMount, tick, untrack } from 'svelte';
	import {
		ChartColumn,
		ChevronDown,
		ChevronLeft,
		ChevronRight,
		ImageUp,
		ListMusic,
		Music2,
		Pause,
		Play,
		X
	} from '@lucide/svelte';
	import type { Session } from '../connection';
	import type { OnPlay } from '../catalog/catalog';
	import { uiText, uiFormat } from '../i18n';
	import { player } from '../player';
	import { playlists, readPlaylist, type Playlist } from '../catalog/playlists';
	import {
		yearReviewReader,
		getRecapInsights,
		listReviewYears,
		recapTracks,
		saveRecapPlaylist,
		type RecapInsights,
		type YearReview,
		type YearSummary
	} from './review';
	import { chapterTitle, yearChapters, type Chapter } from './chapters';
	import { shareYearReview } from './share';
	import type { HomeRecap } from './yearIndex';
	import YearChapter from './YearChapter.svelte';
	import YearHistory from './YearHistory.svelte';
	import YearComparison from './YearComparison.svelte';

	type View = 'story' | 'history' | 'compare';
	let {
		session,
		active,
		initialView = 'story',
		offer,
		onplay,
		onclose
	}: {
		session: Session;
		active: boolean;
		initialView?: 'story' | 'history';
		offer?: HomeRecap;
		onplay: OnPlay;
		onclose: () => void;
	} = $props();
	let views = $state.raw<View[]>(untrack(() => [initialView]));
	const view = $derived(views[views.length - 1]);
	let dialog: HTMLDialogElement;
	let viewport = $state<HTMLElement>();
	let years = $state.raw<YearSummary[]>([]);
	let year = $state<number>();
	let review = $state.raw<YearReview | null>(null);
	const emptyInsights: RecapInsights = { genres: [], artistMinutes: [] };
	let insights = $state.raw<RecapInsights>(emptyInsights);
	let indexStatus = $state<'loading' | 'ready' | 'unsupported' | 'empty' | 'failed'>('loading');
	let status = $state<'loading' | 'ready' | 'failed'>('loading');
	let indexAttempt = $state(0),
		detailAttempt = $state(0);
	let autoplayYear: number | undefined;
	const readReview = $derived(yearReviewReader({ ...session }));
	let yearMenu = $state(false);
	let current = $state<Chapter>();
	let automatic = $state(false);
	let reducedMotion = $state(false);
	let visible = $state(true);
	let holding = $state(false);
	let pending = $state<'save' | 'share' | null>(null);
	let saved = $state('');
	let needleDrop = $state.raw<Playlist>();
	let findingRotation = $state(false);
	let rotationRead: AbortController | undefined;
	let notice = $state('');
	let startingMusic = $state(false);
	let soundtrack = $state(false);
	const locale = document.documentElement.lang || navigator.language;
	const chapters = $derived(
		review && review.state !== 'too_few_plays' ? yearChapters(review, insights) : []
	);
	const index = $derived(Math.max(0, current ? chapters.indexOf(current) : 0));
	const tracks = $derived(review && review.state !== 'too_few_plays' ? recapTracks(review) : []);
	const now = $derived($player.tracks[$player.index]);
	const ownQueue = $derived(
		soundtrack &&
			!!tracks.length &&
			$player.tracks[0]?.id === tracks[0].id &&
			tracks.some((t) => t.id === now?.id)
	);

	$effect(() => {
		const owner = session,
			opening = offer,
			start = initialView,
			retry = indexAttempt;
		const request = new AbortController();
		year = autoplayYear = undefined;
		years = [];
		indexStatus = 'loading';
		const index =
			opening && !retry ? Promise.resolve(opening.years) : listReviewYears(owner, request.signal);
		void index
			.then((list) => {
				if (request.signal.aborted) return;
				years = list ?? [];
				if (!list?.length) {
					indexStatus = list ? 'empty' : 'unsupported';
					return;
				}
				indexStatus = 'ready';
				if (start === 'story') {
					const first =
						list.find((item) => item.year === opening?.year) ??
						list.find((item) => item.state !== 'too_few_plays') ??
						list[0];
					autoplayYear = first.year;
					year = first.year;
				}
			})
			.catch(() => {
				if (!request.signal.aborted) indexStatus = 'failed';
			});
		return () => request.abort();
	});

	$effect(() => {
		const owner = session,
			read = readReview,
			requestedYear = year;
		void detailAttempt;
		const request = new AbortController();
		review = null;
		needleDrop = undefined;
		findingRotation = false;
		insights = emptyInsights;
		current = undefined;
		automatic = false;
		pending = null;
		soundtrack = false;
		startingMusic = false;
		saved = notice = '';
		if (!requestedYear) return;
		status = 'loading';
		void read(requestedYear, request.signal)
			.then((data) => {
				if (request.signal.aborted) return;
				review = data;
				status = 'ready';
				if (data.state === 'too_few_plays') return;
				current = yearChapters(data, emptyInsights)[0];
				// Only the explicit Play entry starts a soundtrack. Reading another year's stats
				// or opening a comparison should leave the listener's queue alone.
				if (
					autoplayYear === data.year &&
					view === 'story' &&
					active &&
					!document.hidden &&
					recapTracks(data).length
				) {
					autoplayYear = undefined;
					void startMusic(data);
				}
				if (data.top_genres !== undefined) {
					findingRotation = true;
					void playlists(owner, request.signal).then(lists => {
						if (!request.signal.aborted) needleDrop = lists.find(list =>
							list.is_owner && list.rotation?.idea === 'needle_drop' && list.rotation.year === data.year);
					}).catch(() => {}).finally(() => {
						if (!request.signal.aborted) findingRotation = false;
					});
				}
				void getRecapInsights(owner, data, request.signal)
					.then((value) => {
						if (!request.signal.aborted) insights = value;
					})
					.catch(() => {}); // Library tags are optional. The annual recap is usable without them.
			})
			.catch(() => {
				if (!request.signal.aborted) status = 'failed';
			});
		return () => { request.abort(); rotationRead?.abort(); };
	});

	async function playNeedleDrop() {
		const list = needleDrop;
		if (!list || startingMusic) return;
		const job = new AbortController();
		rotationRead = job;
		startingMusic = true;
		notice = '';
		try {
			const { tracks } = await readPlaylist(session, list, job.signal);
			job.signal.throwIfAborted();
			if (!active || view !== 'story' || needleDrop?.id !== list.id) return;
			if (!tracks.length) throw Error(uiText('No recap songs are available in your library.'));
			await onplay(tracks, 0);
			if (!job.signal.aborted) onclose();
		} catch (error) {
			if (!job.signal.aborted) notice = error instanceof Error ? error.message : uiText('Please try again.');
		} finally {
			if (!job.signal.aborted) startingMusic = false;
		}
	}

	async function startMusic(data: YearReview) {
		const queue = recapTracks(data);
		if (!queue.length || startingMusic || data !== review || !active) return;
		startingMusic = true;
		notice = '';
		try {
			await onplay(queue, 0);
			if (data === review) soundtrack = true;
		} catch {
			if (data === review)
				notice = uiText('Could not start the soundtrack. You can still swipe through your year.');
		} finally {
			if (data === review) startingMusic = false;
		}
	}
	async function toggleMusic() {
		if (!review) return;
		if (!ownQueue) {
			await startMusic(review);
			return;
		}
		try {
			await player.toggle();
		} catch {
			notice = uiText('Could not change playback.');
		}
	}
	function focusView(selector: string) {
		void tick().then(() => {
			if (dialog?.open) dialog.querySelector<HTMLElement>(selector)?.focus({ preventScroll: true });
		});
	}
	function showView(target: View) {
		yearMenu = false;
		automatic = holding = false;
		autoplayYear = undefined;
		clearTimeout(settleTimer);
		if (target === view) return;
		const existing = views.indexOf(target);
		views = existing >= 0 ? views.slice(0, existing + 1) : [...views, target];
		focusView(target === 'story' ? '.year-button, .close' : 'h2');
	}
	function chooseYear(value: number) {
		showView('story');
		year = value;
		focusView('.year-button, .close');
	}

	function move(to: number, smooth = true) {
		if (!viewport || to < 0 || to >= chapters.length) return;
		viewport.scrollTo({
			left: to * viewport.clientWidth,
			behavior: smooth && !reducedMotion ? 'smooth' : 'instant'
		});
	}
	let settleTimer: number;
	function scrolling() {
		clearTimeout(settleTimer);
		settleTimer = window.setTimeout(scrolled, 110);
	}
	function scrolled() {
		clearTimeout(settleTimer);
		if (!viewport?.clientWidth) return;
		current =
			chapters[
				Math.max(
					0,
					Math.min(chapters.length - 1, Math.round(viewport.scrollLeft / viewport.clientWidth))
				)
			];
	}
	// When a late genre lookup inserts a slide, or the screen rotates, keep the current chapter.
	$effect(() => {
		const el = viewport,
			pages = chapters;
		if (!el || !pages.length) return;
		const align = () => {
			const at = Math.max(0, pages.indexOf(untrack(() => current)!));
			el.scrollTo({ left: at * el.clientWidth, behavior: 'instant' });
		};
		align();
		const resize = new ResizeObserver(align);
		resize.observe(el);
		return () => resize.disconnect();
	});
	$effect(() => {
		if (
			view !== 'story' ||
			!automatic ||
			!active ||
			!visible ||
			yearMenu ||
			pending ||
			holding ||
			index >= chapters.length - 1
		)
			return;
		const next = index + 1;
		const timer = window.setTimeout(() => move(next), 9500);
		return () => window.clearTimeout(timer);
	});
	$effect(() => {
		if (active) {
			if (!dialog.open) dialog.showModal();
		} else if (dialog.open) dialog.close();
	});
	function back() {
		if (yearMenu) {
			yearMenu = false;
			focusView('.year-button');
		} else if (views.length > 1) {
			const from = view;
			views = views.slice(0, -1);
			const target = views[views.length - 1];
			if (from === 'compare') focusView('[data-open-compare]');
			else if (target === 'history') focusView('[data-history-year="' + year + '"]');
			else focusView('.year-button, .close');
		} else onclose();
	}
	function keyboard(event: KeyboardEvent) {
		if (!active || event.altKey || event.ctrlKey || event.metaKey) return;
		if (event.key === 'Escape') {
			event.preventDefault();
			event.stopPropagation();
			back();
		}
		if (view !== 'story' || yearMenu) return;
		if (event.key === 'ArrowRight' || event.key === 'ArrowLeft') {
			event.preventDefault();
			move(index + (event.key === 'ArrowRight' ? 1 : -1));
		}
	}
	onMount(() => {
		const motion = matchMedia('(prefers-reduced-motion: reduce)');
		const syncMotion = () => {
			reducedMotion = motion.matches;
			if (motion.matches) automatic = false;
		};
		const visibility = () => {
			visible = !document.hidden;
		};
		const nativeBack = (event: Event) => {
			if (!active || !dialog.open || event.defaultPrevented) return;
			event.preventDefault();
			back();
		};
		syncMotion();
		visibility();
		motion.addEventListener('change', syncMotion);
		document.addEventListener('visibilitychange', visibility);
		window.addEventListener('dn-back', nativeBack);
		return () => {
			clearTimeout(settleTimer);
			motion.removeEventListener('change', syncMotion);
			document.removeEventListener('visibilitychange', visibility);
			window.removeEventListener('dn-back', nativeBack);
		};
	});

	async function finish(action: 'save' | 'share') {
		if (!review || pending) return;
		const data = review;
		pending = action;
		notice = '';
		try {
			if (action === 'share') {
				const result = await shareYearReview(data);
				if (review === data && result === 'saved') notice = uiText('Recap image saved.');
			} else {
				const playlist = await saveRecapPlaylist(session, data);
				if (review === data) {
					saved = playlist.name;
					notice = uiFormat('Saved to your DN playlists · {name}', { name: playlist.name });
				}
			}
		} catch (error) {
			if (data === review)
				notice = error instanceof Error ? error.message : uiText('Please try again.');
		} finally {
			if (data === review) pending = null;
		}
	}
</script>

{#snippet indexMessage()}
	{#if indexStatus === 'loading'}<p role="status">{uiText('Loading your year…')}</p>
	{:else if indexStatus === 'unsupported'}<p>{uiText('Your Year needs DN 3.3 or later.')}</p>
	{:else if indexStatus === 'empty'}<p>{uiText('No listening history yet.')}</p>
	{:else if indexStatus === 'failed'}<p role="alert">{uiText('Could not load your recap.')}</p>
		<button class="retry" onclick={() => indexAttempt++}>{uiText('Retry')}</button>
	{/if}
{/snippet}

{#snippet actions()}
	<div class="actions">
		{#if needleDrop}
			<button class="play-top" disabled={startingMusic} onclick={playNeedleDrop}>
				<Play size={18} />{uiFormat('Play {name}', { name: needleDrop.name })}
			</button>
		{:else if tracks.length && review}
			<button class="play-top" disabled={startingMusic} onclick={() => review && startMusic(review)}
				><Play size={18} />{uiText('Play my top songs')}</button
			>
			<button disabled={findingRotation || !!pending || !!saved} onclick={() => finish('save')}
				><ListMusic size={18} />{saved
					? uiText('Playlist saved')
					: uiText('Create recap playlist')}</button
			>
		{/if}
		<button disabled={!!pending} onclick={() => finish('share')}
			><ImageUp size={18} />{uiText('Share recap image')}</button
		>
	</div>
{/snippet}

<dialog
	bind:this={dialog}
	aria-label={uiText('Your Year')}
	onkeydown={keyboard}
	oncancel={(e) => {
		e.preventDefault();
		back();
	}}
>
	<div class="frame">
		<header class="story-header">
			{#if views.length > 1}
				<button class="icon" aria-label={uiText('Back')} onclick={back}
					><ChevronLeft size={21} /></button
				>
			{/if}
			<div class="brand">
				<Music2 size={17} aria-hidden="true" /><strong>{uiText('Your Year')}</strong>
			</div>
			{#if view === 'story' && years.length >= 2}
				<button
					class="compare-shortcut"
					data-open-compare
					aria-label={uiText('Compare years')}
					title={uiText('Compare years')}
					onclick={() => showView('compare')}
					><ChartColumn size={18} /><span>{uiText('Compare years')}</span></button
				>
			{/if}
			{#if view === 'story' && years.length > 1}
				<div class="switcher">
					<button
						class="year-button"
						aria-label={uiText('Choose a recap year')}
						aria-expanded={yearMenu}
						onclick={() => (yearMenu = !yearMenu)}>{year}<ChevronDown size={15} /></button
					>
					{#if yearMenu}<div class="years" role="group" aria-label={uiText('Choose a recap year')}>
							{#each years as item (item.year)}<button
									aria-pressed={year === item.year}
									onclick={() => chooseYear(item.year)}>{item.year}</button
								>{/each}
							<button onclick={() => showView('history')}>{uiText('Recap history')}</button>
						</div>{/if}
				</div>
			{:else if view === 'story' && year}<strong class="year-label">{year}</strong>{/if}
			<button class="icon close" aria-label={uiText('Close recap')} onclick={onclose}
				><X size={21} /></button
			>
		</header>
		{#if view === 'history'}
			<YearHistory {years} {locale} onselect={chooseYear} oncompare={() => showView('compare')}
				>{@render indexMessage()}</YearHistory
			>
		{:else if view === 'compare'}
			<YearComparison
				{readReview}
				{years}
				initialYear={year ??
					years.find((item) => item.state !== 'too_few_plays')?.year ??
					years[0]?.year}
			/>
		{:else if indexStatus === 'ready' && status === 'ready' && review && chapters.length}
			<div class="timeline" aria-hidden="true">
				{#each chapters as chapter, i (chapter)}<i class:past={i <= index}></i>{/each}
			</div>
			<div
				role="region"
				aria-label={uiText('Your Year')}
				class="viewport"
				bind:this={viewport}
				onscroll={scrolling}
				onscrollend={scrolled}
				onpointerdown={() => (holding = true)}
				onpointerup={() => (holding = false)}
				onpointercancel={() => (holding = false)}
				onpointerleave={() => (holding = false)}
			>
				{#each chapters as chapter, i (chapter)}
					<div class="page" aria-hidden={i !== index}>
						<YearChapter
							playing={active && visible && ownQueue && $player.playing && i === index}
							inactive={i !== index}
							{review}
							{chapter}
							{session}
							{insights}
							{locale}
							{actions}
						/>
					</div>
				{/each}
			</div>
			<footer>
				<div class="navigation">
					<button
						class="icon"
						disabled={index === 0}
						aria-label={uiText('Previous slide')}
						onclick={() => move(index - 1)}><ChevronLeft /></button
					>
					<span class="page-count" aria-live={automatic ? 'off' : 'polite'}
						>{index + 1} / {chapters.length}<span class="sr">
							· {uiText(chapterTitle(chapters[index], review))}</span
						></span
					>
					{#if review.state === 'in_progress'}<span class="so-far">{uiText('Year so far')}</span
						>{/if}
					<button
						class="icon slides-toggle"
						disabled={index === chapters.length - 1}
						aria-label={automatic ? uiText('Pause slides') : uiText('Play slides automatically')}
						aria-pressed={automatic}
						onclick={() => (automatic = !automatic)}
					>
						{#if automatic}<Pause size={18} />{:else}<Play size={18} />{/if}
					</button>
					<button
						class="icon"
						disabled={index === chapters.length - 1}
						aria-label={uiText('Next slide')}
						onclick={() => move(index + 1)}><ChevronRight /></button
					>
				</div>
				{#if tracks.length}
					<button
						class="sound"
						disabled={startingMusic}
						onclick={toggleMusic}
						aria-label={ownQueue && $player.playing
							? uiText('Pause soundtrack')
							: uiText('Play soundtrack')}
					>
						{#if ownQueue && $player.playing}<Pause size={17} />{:else}<Play size={17} />{/if}
						<span>{ownQueue ? now.title : tracks[0].title}</span><small
							>{ownQueue ? now.artist : tracks[0].artist}</small
						>
					</button>
				{/if}
			</footer>
		{:else}
			<div class="message">
				{#if indexStatus !== 'ready'}{@render indexMessage()}
				{:else if status === 'loading'}<p role="status">{uiText('Loading your year…')}</p>
				{:else if status === 'failed'}<h2>{uiText('Could not load your recap.')}</h2>
					<button onclick={() => detailAttempt++}>{uiText('Retry')}</button>
				{:else if review?.state === 'too_few_plays'}
					<h2>
						{review.plays === 1
							? uiText('1 play')
							: uiFormat('{count} plays', {
									count: new Intl.NumberFormat(locale).format(review.plays)
								})}
					</h2>
					<p>{uiText('Your full recap opens after 30 plays across 5 artists in a year.')}</p>
				{/if}
			</div>
		{/if}
		{#if view === 'story' && notice}<p class="notice" role="status">{notice}</p>{/if}
	</div>
</dialog>

<style>
	dialog {
		--panel-fill: #201a29;
		--material-overlay: none;
		--material-filter: none;
		--material-shadow: none;
		position: fixed;
		inset: 0;
		box-sizing: border-box;
		width: 100%;
		max-width: none;
		height: 100%;
		max-height: none;
		margin: 0;
		padding: 0;
		border: 0;
		border-radius: 0;
		background: #201a29;
		color: #fff5ea;
		overflow: hidden;
	}
	dialog::backdrop {
		background: #201a29;
	}
	.frame {
		width: 100%;
		height: 100%;
		max-width: 68rem;
		margin: auto;
		display: flex;
		flex-direction: column;
		box-sizing: border-box;
		padding: env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom)
			env(safe-area-inset-left);
	}
	.story-header,
	.navigation,
	.brand,
	.sound,
	.actions button,
	.year-button {
		display: flex;
		align-items: center;
	}
	.story-header {
		padding: 0.28rem 0.68rem;
		flex: 0 0 auto;
		gap: 0.3rem;
	}
	.brand {
		gap: 0.45rem;
		font-size: 1rem;
	}
	.brand :global(svg) {
		color: #daed8a;
	}
	.brand {
		margin-inline-end: auto;
	}
	.compare-shortcut {
		display: inline-flex;
		align-items: center;
		justify-content: center;
		gap: 0.4rem;
		min-width: 44px;
		min-height: 44px;
		padding: 0.3rem 0.45rem;
		color: #e2ef95;
		font-size: 0.85rem;
	}
	@media (max-width: 24rem) {
		.compare-shortcut span {
			display: none;
		}
	}

	.switcher {
		position: relative;
		z-index: 3;
	}
	.year-label {
		font-variant-numeric: tabular-nums;
		font-size: 0.9rem;
	}
	button {
		font: inherit;
		color: inherit;
		border: 0;
		box-shadow: none;
		background: transparent;
		cursor: pointer;
	}
	button:focus-visible {
		outline: 2px solid #f0c867;
		outline-offset: -3px;
	}
	button:disabled {
		opacity: 0.38;
		cursor: default;
	}
	.icon,
	.year-button {
		display: inline-flex;
		width: 44px;
		height: 44px;
		justify-content: center;
		align-items: center;
		padding: 0;
		border-radius: 50%;
	}
	.year-button {
		width: auto;
		border-radius: 0.5rem;
		gap: 0.2rem;
		font-weight: 650;
		padding-inline: 0.55rem;
	}
	.years {
		position: absolute;
		top: 100%;
		right: 0;
		display: grid;
		min-width: 7rem;
		max-height: 44dvh;
		overflow: auto;
		padding: 0.25rem;
		border-radius: 0.7rem;
		background: #382d42;
		box-shadow: 0 0.5rem 1.5rem #0006;
	}
	.years button {
		min-height: 44px;
		border-radius: 0.45rem;
	}
	.years button[aria-pressed='true'] {
		background: #ddec91;
		color: #291f30;
	}
	.timeline {
		display: flex;
		gap: 3px;
		margin: 0 0.8rem 0.5rem;
	}
	.timeline i {
		flex: 1;
		height: 3px;
		border-radius: 3px;
		background: #5e5364;
	}
	.timeline .past {
		background: #ddec91;
	}
	.viewport {
		width: 100%;
		min-height: 0;
		flex: 1;
		display: flex;
		overflow-x: auto;
		overflow-y: hidden;
		scroll-snap-type: x mandatory;
		overscroll-behavior-x: contain;
		scrollbar-width: none;
	}
	.viewport::-webkit-scrollbar {
		display: none;
	}
	.page {
		flex: 0 0 100%;
		min-width: 0;
		height: 100%;
		scroll-snap-align: start;
		scroll-snap-stop: always;
	}
	footer {
		flex: none;
		padding: 0.18rem 0.65rem 0.35rem;
	}
	.navigation {
		gap: 0.4rem;
	}
	.slides-toggle {
		margin-left: auto;
	}
	.page-count,
	.so-far {
		font-size: 0.82rem;
	}
	.page-count {
		font-variant-numeric: tabular-nums;
	}
	.so-far {
		color: #d3c5d9;
	}
	.sound {
		width: 100%;
		gap: 0.6rem;
		min-height: 44px;
		padding: 0.45rem 0.65rem;
		text-align: start;
		background: #392e43;
		border-radius: 0.55rem;
	}
	.sound :global(svg) {
		flex: none;
		color: #e6eea4;
	}
	.sound span,
	.sound small {
		white-space: nowrap;
		overflow: hidden;
		text-overflow: ellipsis;
	}
	.sound span {
		font-weight: 700;
	}
	.sound small {
		color: #dfd0e4;
		margin-left: auto;
	}
	.actions {
		display: grid;
		gap: 0.55rem;
	}
	.actions button,
	.retry,
	.message button {
		min-height: 44px;
		border-radius: 0.6rem;
		padding: 0.65rem 0.9rem;
		text-align: start;
		gap: 0.6rem;
		justify-content: flex-start;
		background: #4a3958;
		color: #fff4e5;
		font-weight: 650;
	}
	.actions button.play-top,
	.retry,
	.message button {
		background: #e2ef95;
		color: #33233d;
	}
	.message {
		flex: 1;
		display: grid;
		place-content: center;
		justify-items: start;
		gap: 0.65rem;
		padding: 1.6rem;
	}
	.message h2,
	.message p,
	.notice {
		margin: 0;
	}
	.message h2 {
		color: #e2ef95;
	}
	.notice {
		padding: 0.35rem 1rem;
		font-size: 0.86rem;
		color: #f8eabf;
		max-height: 20%;
		overflow: auto;
	}
	.sr {
		position: absolute;
		width: 1px;
		height: 1px;
		overflow: hidden;
		clip-path: inset(50%);
	}
	@media (max-height: 420px) and (orientation: landscape) {
		.story-header {
			padding-block: 0;
		}
		footer {
			display: flex;
			align-items: center;
			gap: 1rem;
		}
		.navigation {
			flex: 1;
		}
		.sound {
			width: 42%;
		}
		.story-header .icon,
		.year-button {
			height: 36px;
		}
	}
</style>
