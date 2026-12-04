import { coverCrop } from '../catalog/playlistCoverImage';
import { maxPlayerStyleBytes } from './playerStyle';
import symbol from '../../assets/otohari-symbol.svg';

const prefix = 'OTOHARI1:';
const maxPayload = 1200;

export async function layoutQrImage(text: string) {
	const { default: encode } = await import('qr');
	const compact = JSON.stringify(JSON.parse(text));
	const zipped = new Blob([compact]).stream().pipeThrough(new CompressionStream('deflate-raw'));
	const bytes = new Uint8Array(await new Response(zipped).arrayBuffer());
	const payload =
		prefix +
		btoa(String.fromCharCode(...bytes))
			.replaceAll('+', '-')
			.replaceAll('/', '_')
			.replace(/=+$/, '');
	if (payload.length > maxPayload)
		throw Error('This layout is too large for one QR code. Use Save layout file.');
	const cells = encode(payload, 'raw', { ecc: 'high', border: 4 });
	const canvas = document.createElement('canvas');
	canvas.width = canvas.height = 1080;
	const ctx = canvas.getContext('2d')!;
	const step = Math.floor(canvas.width / cells.length);
	const offset = Math.floor((canvas.width - cells.length * step) / 2);
	ctx.fillStyle = '#fff';
	ctx.fillRect(0, 0, canvas.width, canvas.height);
	ctx.fillStyle = '#101410';
	cells.forEach((row, y) =>
		row.forEach((on, x) => {
			if (on) ctx.fillRect(offset + x * step, offset + y * step, step, step);
		})
	);
	const logo = new Image();
	logo.src = symbol;
	await logo.decode();
	ctx.fillStyle = '#fff';
	ctx.fillRect(460, 485, 160, 110);
	ctx.fillStyle = '#101410';
	ctx.fillRect(466, 491, 148, 98);
	ctx.drawImage(logo, 480, 502, 120, 76);
	return canvas.toDataURL('image/png');
}

export async function readLayoutQr(file: File) {
	try {
		await coverCrop(file); // Check dimensions and frame count before decoding pixels.
	} catch {
		throw Error('Choose a smaller PNG or JPEG photo or screenshot of the QR code.');
	}
	const { default: decode } = await import('qr/decode.js');
	const image = new Image();
	const url = URL.createObjectURL(file);
	let payload: string;
	try {
		image.src = url;
		await image.decode();
		const scale = Math.min(1, 1800 / Math.max(image.naturalWidth, image.naturalHeight));
		const canvas = document.createElement('canvas');
		canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
		canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
		const ctx = canvas.getContext('2d')!;
		ctx.drawImage(image, 0, 0, canvas.width, canvas.height);
		payload = decode(ctx.getImageData(0, 0, canvas.width, canvas.height));
	} catch {
		throw Error('Could not read a QR code. Include the white border and try again.');
	} finally {
		URL.revokeObjectURL(url);
	}
	if (
		payload.length > maxPayload ||
		!payload.startsWith(prefix) ||
		!/^[A-Za-z0-9_-]+$/.test(payload.slice(prefix.length))
	)
		throw Error('Choose an OtoHari layout QR code.');
	const encoded = payload.slice(prefix.length).replaceAll('-', '+').replaceAll('_', '/');
	const bytes = Uint8Array.from(atob(encoded), (c) => c.charCodeAt(0));
	const reader = new Blob([bytes])
		.stream()
		.pipeThrough(new DecompressionStream('deflate-raw'))
		.getReader();
	const chunks: Uint8Array<ArrayBuffer>[] = [];
	let size = 0;
	try {
		for (;;) {
			const { done, value } = await reader.read();
			if (done) break;
			size += value.length;
			if (size > maxPlayerStyleBytes) {
				await reader.cancel();
				throw Error('Layout size limit exceeded.');
			}
			chunks.push(Uint8Array.from(value));
		}
		return new TextDecoder('utf-8', { fatal: true }).decode(await new Blob(chunks).arrayBuffer());
	} catch {
		throw Error('This layout QR code is damaged or exceeds the layout size limit.');
	} finally {
		reader.releaseLock();
	}
}
