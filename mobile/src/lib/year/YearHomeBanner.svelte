<script lang="ts">
	import { ArrowRight, X } from '@lucide/svelte';
	import type { Session } from '../connection';
	import { uiFormat, uiText } from '../i18n';
	import { yearBannerPreference } from './bannerPreference';
	import { getHomeRecap, type HomeRecap } from './yearIndex';

	let {
		session,
		owner,
		active,
		onopen
	}: {
		session: Session;
		owner: string;
		active: boolean;
		onopen: (offer: HomeRecap, trigger: HTMLButtonElement) => void;
	} = $props();

	const preference = $derived(yearBannerPreference(session.serverUrl, owner));
	let offer = $state.raw<HomeRecap | null>(null);

	$effect(() => {
		if (!active) return;
		const account = session,
			listener = owner;
		let request: AbortController | undefined;
		let midnight: number;
		function refreshVisible() {
			window.clearTimeout(midnight);
			request?.abort();
			if (document.hidden) return;
			const controller = new AbortController();
			request = controller;
			void getHomeRecap(account, listener, controller.signal).then(
				(latest) => {
					if (!controller.signal.aborted) offer = latest;
				},
				() => {
					if (!controller.signal.aborted) offer = null;
				}
			);
			const now = new Date();
			const tomorrow = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
			midnight = window.setTimeout(refreshVisible, Math.max(1, tomorrow.getTime() - now.getTime()));
		}
		refreshVisible();
		document.addEventListener('visibilitychange', refreshVisible);
		return () => {
			request?.abort();
			window.clearTimeout(midnight);
			document.removeEventListener('visibilitychange', refreshVisible);
		};
	});
</script>

{#if offer && offer.year > $preference}
	<section class="year-banner" aria-label={uiText('Your Year')}>
		<button class="open" onclick={(event) => offer && onopen(offer, event.currentTarget)}>
			<span class="sleeve" aria-hidden="true"><span class="disc"></span></span>
			<span class="copy">
				<strong>{uiFormat('Your Year {year}', { year: offer.year })}</strong>
				<span class="action"
					>{uiText('Play your recap')} <ArrowRight size={14} aria-hidden="true" /></span
				>
			</span>
		</button>
		<button
			class="dismiss"
			aria-label={uiText('Dismiss Your Year banner')}
			onclick={() => offer && preference.dismiss(offer.year)}
			><X size={19} aria-hidden="true" /></button
		>
	</section>
{/if}

<style>
	.year-banner {
		display: flex;
		align-items: center;
		gap: 0.125rem;
		padding: 0.375rem;
		margin: 0 0 1rem;
		background: color-mix(in srgb, var(--accent) 8%, var(--surface));
		color: var(--text);
		border: 1px solid color-mix(in srgb, var(--accent) 22%, var(--line));
		border-radius: var(--radius);
	}
	.year-banner button {
		margin: 0;
		color: inherit;
		background: transparent;
		border: 0;
		box-shadow: none;
		border-radius: calc(var(--radius) * 0.7);
	}
	button:focus-visible {
		outline: 2px solid var(--accent);
		outline-offset: -2px;
	}
	.open {
		flex: 1 1 auto;
		min-width: 0;
		display: flex;
		align-items: center;
		gap: 0.8rem;
		padding: 0.25rem;
		text-align: start;
	}
	.sleeve {
		display: grid;
		overflow: hidden;
		place-items: center;
		flex: 0 0 3rem;
		height: 3rem;
		border-radius: 0.45rem;
		background: #f79275;
	}
	.disc {
		width: 3.55rem;
		aspect-ratio: 1;
		transform: translate(9%, 8%);
		border-radius: 50%;
		background:
			radial-gradient(circle, #292142 0 3%, #edfb9c 4% 20%, transparent 21%),
			repeating-radial-gradient(circle, #292142 0 7%, #b4a3d5 8% 10%, #292142 11% 15%);
	}
	.copy {
		display: grid;
		min-width: 0;
		gap: 0.2rem;
		overflow-wrap: anywhere;
	}
	.copy strong {
		font-size: 1.05rem;
		line-height: 1.2;
	}
	.action {
		color: var(--muted);
		font-size: 0.82rem;
		line-height: 1.4;
	}
	.action :global(svg) {
		display: inline;
		margin-inline-start: 0.2rem;
		vertical-align: -0.15em;
	}
	.dismiss {
		display: grid;
		flex: none;
		place-content: center;
		width: 44px;
		height: 44px;
		padding: 0;
	}
</style>
