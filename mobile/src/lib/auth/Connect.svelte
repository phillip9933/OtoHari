<script lang="ts">
	import { tr, uiText } from '../i18n';
	import { playBuild } from '../distribution';
	import { TriangleAlert } from '@lucide/svelte';
	import { onMount } from 'svelte';
	import { Browser } from '@capacitor/browser';
	import { Capacitor } from '@capacitor/core';
	import {
		isHttpServer,
		loginMethods,
		pendingLogoutServers,
		serverAddress,
		useToken,
		usePassword,
		type Session,
		type LoginMethods
	} from '../connection';
	import { cancelPairing, openSignIn, watchSignIn } from './pairing';

	let { onconnected }: { onconnected: (session: Session) => void } = $props();
	let address = $state('');
	let allowHttp = $state(false);
	const insecure = $derived(isHttpServer(address));
	let pendingServers = $state<string[]>([]);
	let methods = $state<LoginMethods | null>(null);
	let busy = $state(false);
	let waiting = $state(false);
	let approvedServer = $state('');
	let checking = $state(false);
	let handoff: ReturnType<typeof watchSignIn>;
	let error = $state('');
	let method = $state<'password' | 'jellyfin' | 'token' | null>(null);
	let username = $state('');
	let secret = $state('');
	let browserProvider = $derived(
		[methods?.oidc && 'single sign-on (OIDC)', methods?.plex && 'Plex'].filter(Boolean).join(' or ')
	);
	const native = Capacitor.isNativePlatform();
	let submitLabel = $derived.by(() => {
		if (busy || checking) return 'Connecting…';
		if (approvedServer) return 'Retry connection';
		if (!methods) return 'Continue';
		if (method) return 'Sign in';
		return waiting ? 'Restart browser sign-in' : 'Continue in browser';
	});
	function failure(cause: unknown) {
		error = cause instanceof Error ? cause.message : 'Could not connect to DroppedNeedle.';
	}
	onMount(() => {
		address = localStorage.getItem('dn.lastServer') ?? '';
		handoff = watchSignIn(
			onconnected,
			(cause, retryable) => {
				checking = false;
				if (!retryable) {
					approvedServer = '';
					waiting = false;
				}
				failure(cause);
			},
			(server) => {
				address = approvedServer = server;
				checking = true;
				error = '';
			}
		);
		let active = true;
		const refreshPending = () =>
			void pendingLogoutServers()
				.then((servers) => {
					if (active) pendingServers = servers;
				})
				.catch(failure);
		window.addEventListener('dn-device-sessions', refreshPending);
		refreshPending();
		return () => {
			active = false;
			window.removeEventListener('dn-device-sessions', refreshPending);
			handoff.stop();
		};
	});
	async function submit() {
		if (busy || checking) return;
		busy = true;
		error = '';
		try {
			if (approvedServer) {
				await handoff.retry();
			} else if (!methods) {
				address = serverAddress(address);
				methods = await loginMethods(address, allowHttp);
				localStorage.setItem('dn.lastServer', address);
				method =
					native && !insecure && browserProvider
						? null
						: methods.local
							? 'password'
							: methods.jellyfin
								? 'jellyfin'
								: 'token';
			} else if (method) {
				await cancelPairing();
				const session =
					method === 'token'
						? await useToken(address, secret, allowHttp)
						: await usePassword(address, username, secret, method === 'jellyfin', allowHttp);
				secret = '';
				onconnected(session);
			} else {
				await openSignIn(address);
				waiting = true;
			}
		} catch (cause) {
			failure(cause);
		} finally {
			busy = false;
		}
	}
	async function changeServer() {
		await cancelPairing();
		approvedServer = '';
		checking = false;
		methods = null;
		allowHttp = false;
		method = null;
		error = secret = username = '';
		waiting = false;
	}
	async function select(value: typeof method) {
		await cancelPairing();
		waiting = false;
		method = value;
		secret = '';
		error = '';
	}
</script>

{#snippet httpWarning()}
	<div id="http-warning" class="http-warning">
		<strong
			><TriangleAlert size={17} aria-hidden="true" />{tr(
				'Unencrypted HTTP connection',
				'暗号化されていないHTTP接続'
			)}</strong
		>
		<p>
			{tr(
				'Anyone able to intercept this connection can read or alter your password, session token, and music traffic. Use HTTPS whenever possible.',
				'この接続を傍受できる第三者は、パスワード、セッショントークン、音楽の通信内容を読み取ったり改変したりできます。可能な限りHTTPSを使用してください。'
			)}
		</p>
	</div>
{/snippet}

<section class="connect" data-part="connect">
	{#each pendingServers as server (server)}
		<div role="status">
			<p>
				{uiText('Signed out on this device. OtoHari will retry server sign-out when connected.')}
				{server}
			</p>
			<button
				class="text-button"
				onclick={() =>
					Browser.open({ url: serverAddress(server) + '/profile#sessions' }).catch(failure)}
				>{uiText('Manage server sessions')}</button
			>
		</div>
	{/each}
	<form
		onsubmit={(event) => {
			event.preventDefault();
			void submit();
		}}
	>
		<h1>{methods || approvedServer ? uiText('Sign in') : uiText('Connect your server')}</h1>
		{#if approvedServer}
			<div class="server">
				<span>{approvedServer}</span><button
					type="button"
					class="text-button"
					onclick={() => void changeServer()}>{uiText('Change server')}</button
				>
			</div>
			<p>
				{checking
					? uiText('Connecting to your server…')
					: uiText('Your browser sign-in is ready. Reconnect to your server to finish.')}
			</p>
		{:else if !methods}
			<p>{uiText('OtoHari is an unofficial music player for DroppedNeedle.')}</p>
			<label
				>{uiText('Server address')}<input
					required
					bind:value={address}
					oninput={() => (allowHttp = false)}
					disabled={busy}
					placeholder="https://music.example.com"
					autocomplete="url"
					inputmode="url"
					autocapitalize="none"
					spellcheck="false"
				/></label
			>
			{#if insecure && playBuild}
				<p>{tr('The Google Play version requires HTTPS.', 'Google Play版ではHTTPSが必要です。')}</p>
			{:else if insecure}
				{@render httpWarning()}
				<label class="http-consent">
					<input
						type="checkbox"
						bind:checked={allowHttp}
						disabled={busy}
						aria-describedby="http-warning"
					/>
					<span
						>{tr(
							'Allow unencrypted HTTP for this server',
							'このサーバーへの暗号化されていないHTTP接続を許可'
						)}</span
					>
				</label>
			{/if}
		{:else}
			<div class="server">
				<span>{address}</span><button
					type="button"
					class="text-button"
					disabled={busy}
					onclick={() => void changeServer()}>{uiText('Change')}</button
				>
			</div>
			{#if insecure}
				{@render httpWarning()}
				{#if browserProvider}<p>
						{tr('Browser sign-in requires HTTPS.', 'ブラウザーでのサインインにはHTTPSが必要です。')}
					</p>{/if}
			{/if}
			{#if method && method !== 'token'}
				<label
					>{method === 'jellyfin'
						? uiText('Jellyfin username')
						: browserProvider
							? uiText('DroppedNeedle username')
							: uiText('Username')}<input
						required
						bind:value={username}
						autocomplete="username"
						autocapitalize="none"
					/></label
				>
				<label
					>{method === 'jellyfin'
						? uiText('Jellyfin password')
						: browserProvider
							? uiText('DroppedNeedle password')
							: uiText('Password')}<input
						required
						type="password"
						bind:value={secret}
						autocomplete="current-password"
					/></label
				>
			{:else if method === 'token'}
				<label
					>{uiText('Device session token')}<input
						required
						type="password"
						bind:value={secret}
						autocomplete="off"
						autocapitalize="none"
						spellcheck="false"
					/></label
				>
				<p>
					{uiText(
						'Use a DroppedNeedle v3 device session token. Music-app passwords work only with Subsonic and Jellyfin.'
					)}
				</p>
			{:else}
				<p>
					{waiting
						? uiText('Finish signing in in your browser, then return to this app.')
						: uiText(
								'Your server will open in your browser so you can use your usual sign-in method.'
							)}
				</p>
				<p>
					{uiText(
						'Browser sign-in requires DroppedNeedle 3.2 or later with OtoHari registered under Settings → Connect Apps.'
					)}
				</p>
			{/if}
		{/if}
		{#if error}<p role="alert">{error}</p>{/if}
		<button class="primary" type="submit" disabled={busy || checking || (insecure && !allowHttp)}
			>{uiText(submitLabel)}</button
		>
	</form>
	{#if methods && !approvedServer}
		<div class="methods">
			{#if native && !insecure && method}<button class="text-button" onclick={() => select(null)}
					>{uiText('Use browser sign-in')}</button
				>{/if}
			{#if methods.local && method !== 'password'}<button
					class="text-button"
					onclick={() => select('password')}>{uiText('Use DroppedNeedle password')}</button
				>{/if}
			{#if methods.jellyfin && method !== 'jellyfin'}<button
					class="text-button"
					onclick={() => select('jellyfin')}>{uiText('Use Jellyfin sign-in')}</button
				>{/if}
			{#if method !== 'token'}<button class="text-button" onclick={() => select('token')}
					>{uiText('Use device session token')}</button
				>{/if}
			{#if browserProvider && !insecure}<button
					class="text-button"
					onclick={() => Browser.open({ url: address + '/' }).catch(failure)}
					>{uiText('Open web player')}</button
				>{/if}
		</div>
	{/if}
</section>

<style>
	.connect {
		margin: auto;
		width: min(100%, 32rem);
		padding: clamp(2rem, 8vh, 5rem) var(--gap, 1.2rem) 2rem;
	}
	.http-warning {
		border-inline-start: 3px solid var(--accent);
		background: var(--surface);
		padding: 0.75rem;
		display: grid;
		gap: 0.4rem;
	}
	.http-warning strong,
	.http-consent {
		display: flex;
		align-items: center;
		gap: 0.55rem;
	}
	.http-consent {
		min-height: 44px;
	}
	.http-consent input {
		flex: none;
	}
	.server {
		display: flex;
		align-items: center;
		gap: 0.6rem;
	}
	form {
		display: grid;
		gap: 1rem;
	}
	h1,
	p {
		margin: 0;
	}
	label {
		display: grid;
		gap: 0.35rem;
	}
	.server {
		justify-content: space-between;
		overflow-wrap: anywhere;
	}
	.methods {
		display: flex;
		flex-wrap: wrap;
		gap: 0 1rem;
		margin-top: 0.65rem;
	}
	p,
	.server span {
		color: var(--muted);
	}
</style>
