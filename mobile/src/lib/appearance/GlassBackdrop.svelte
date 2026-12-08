<script lang="ts">
	let { src, onload, onerror }: { src: string; onload?: (image: HTMLImageElement) => void; onerror: () => void } = $props();
</script>

<img class="glass-cover" {src} alt="" aria-hidden="true" onload={(event) => onload?.(event.currentTarget as HTMLImageElement)} {onerror} />

<style>
	.glass-cover {
		position: absolute;
		top: -32px;
		left: -32px;
		width: calc(100% + 64px);
		height: calc(100% + 64px);
		max-width: none;
		object-fit: cover;
		filter: blur(24px) brightness(0.40);
		pointer-events: none;
		z-index: -1;
	}
</style>
