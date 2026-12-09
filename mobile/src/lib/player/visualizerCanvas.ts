import type { VisualizerStyle } from './visualizerStyle';

type Frame = { bands: number[] | null; levels: [number, number] };
type Color = readonly [number, number, number];

const spectrum: Color[] = [
	[255, 101, 85],
	[255, 194, 83],
	[209, 250, 105],
	[82, 246, 185],
	[73, 213, 255],
	[94, 126, 255],
	[178, 102, 255],
	[255, 108, 210]
];
const cool: Color[] = [
	[109, 105, 255],
	[99, 184, 255],
	[116, 249, 235]
];
const warm: Color[] = [
	[255, 111, 202],
	[255, 124, 146],
	[255, 209, 110]
];
const mirroredSpectrum = [...warm, ...cool];
const traceLength = 48;

const clamp = (value: number) => Math.max(0, Math.min(1, value));

function colorAt(colors: Color[], position: number) {
	const index = clamp(position) * (colors.length - 1);
	const a = colors[Math.floor(index)];
	const b = colors[Math.ceil(index)];
	const t = index % 1;
	return `rgb(${a.map((value, channel) => Math.round(value + (b[channel] - value) * t)).join(',')})`;
}

// Intermediate columns follow the measured octave bands. They are not extra FFT bins.
function curveAt(values: number[], position: number) {
	const index = clamp(position) * (values.length - 1);
	const left = values[Math.floor(index)] ?? 0;
	const right = values[Math.ceil(index)] ?? left;
	const t = index % 1;
	return left + (right - left) * t * t * (3 - 2 * t);
}

function gradient(ctx: CanvasRenderingContext2D, x: number, end: number, colors: Color[]) {
	const paint = ctx.createLinearGradient(x, 0, end, 0);
	colors.forEach((color, i) =>
		paint.addColorStop(i / (colors.length - 1), 'rgb(' + color.join(',') + ')')
	);
	return paint;
}

function drawBank(
	ctx: CanvasRenderingContext2D,
	width: number,
	height: number,
	values: number[],
	mirror: boolean
) {
	const left = width * 0.075;
	const baseline = height * (mirror ? 0.5 : 0.62);
	const reach = height * (mirror ? 0.4 : 0.49);
	const count = Math.max(28, Math.min(76, Math.floor((width - left * 2) / 5.4)));
	const step = (width - left * 2) / count;
	const rows = Math.max(12, Math.min(27, Math.floor(reach / 5.5)));
	const pitch = reach / rows;
	const led = Math.max(1.4, pitch * 0.63);
	const column = Math.max(1.2, step * 0.68);

	const glow = gradient(ctx, left, width - left, spectrum);
	ctx.globalAlpha = 0.21;
	ctx.fillStyle = glow;
	ctx.fillRect(left, baseline - 0.6, width - left * 2, 1.2);
	for (let i = 0; i < count; i++) {
		const t = i / (count - 1);
		const x = left + step * i + (step - column) / 2;
		const raw = curveAt(values, t);
		const level = Math.pow(raw, 1.22) * rows;
		const hue = colorAt(spectrum, t);
		const reflection = mirror ? colorAt(mirroredSpectrum, t) : hue;
		ctx.fillStyle = hue;
		for (let row = 0; row < rows; row++) {
			ctx.globalAlpha = 0.045 + 0.91 * clamp(level - row);
			ctx.fillRect(x, baseline - (row + 1) * pitch, column, led);
		}
		ctx.fillStyle = reflection;
		const reflectionScale = mirror ? 1 : 0.66;
		const reflectedRows = mirror ? rows : Math.ceil(level);
		for (let row = 0; row < reflectedRows; row++) {
			const intensity = clamp(level - row);
			ctx.globalAlpha = mirror
				? 0.025 + intensity * (0.77 - (row / rows) * 0.23)
				: intensity * 0.37 * Math.pow(1 - row / rows, 2);
			ctx.fillRect(
				x,
				baseline + (row + 0.4) * pitch * reflectionScale,
				column,
				led * reflectionScale
			);
		}
		if (level >= 1) {
			ctx.globalAlpha = 0.55 * clamp(raw * 2);
			ctx.fillStyle = '#f6f5ff';
			ctx.fillRect(x, baseline - Math.ceil(level) * pitch, column, Math.min(1.4, led));
		}
	}
	ctx.globalAlpha = 1;
}

function drawStereo(ctx: CanvasRenderingContext2D, w: number, h: number, values: number[]) {
	const start = w * 0.15;
	const size = w * 0.73;
	const count = 32;
	const step = size / count;
	const bar = Math.min(16, h * 0.13);
	ctx.font = '600 12px system-ui';
	ctx.textBaseline = 'middle';
	values.forEach((value, channel) => {
		const y = h * (channel ? 0.62 : 0.38);
		ctx.fillStyle = '#b9c5d8';
		ctx.fillText(channel ? 'R' : 'L', start - Math.min(22, w * 0.07), y + bar / 2);
		for (let i = 0; i < count; i++) {
			const strength = clamp(value * count - i);
			ctx.fillStyle = colorAt(
				i < count * 0.72 ? cool : warm,
				i < count * 0.72 ? i / (count * 0.72) : (count - 1 - i) / (count * 0.28)
			);
			ctx.globalAlpha = 0.11 + strength * 0.89;
			ctx.fillRect(start + i * step, y, step * 0.71, bar);
		}
		ctx.globalAlpha = 1;
	});
}

function drawRadial(ctx: CanvasRenderingContext2D, w: number, h: number, values: number[]) {
	const size = Math.min(w, h);
	const centerX = w / 2;
	const centerY = h * 0.49;
	const inner = size * 0.21;
	const length = size * 0.205;
	const sweep = Math.PI * 1.7;
	ctx.save();
	ctx.translate(centerX, centerY);
	ctx.rotate(Math.PI / 2 + (2 * Math.PI - sweep) / 2);
	for (const radius of [inner - 5, inner + length + 3]) {
		ctx.beginPath();
		ctx.arc(0, 0, radius, 0, sweep);
		ctx.strokeStyle = '#7581a03e';
		ctx.lineWidth = 1;
		ctx.stroke();
	}
	for (let i = 0; i < 60; i++) {
		const t = i / 59;
		const v = curveAt(values, t);
		const angle = t * sweep;
		const x = Math.cos(angle);
		const y = Math.sin(angle);
		ctx.beginPath();
		ctx.moveTo(x * inner, y * inner);
		ctx.lineTo(x * (inner + 2 + v * length), y * (inner + 2 + v * length));
		ctx.strokeStyle = colorAt(spectrum, t);
		ctx.globalAlpha = 0.2 + v * 0.8;
		ctx.lineWidth = Math.max(1.2, size / 148);
		ctx.lineCap = 'round';
		ctx.stroke();
	}
	ctx.restore();
}

function drawRibbons(
	ctx: CanvasRenderingContext2D,
	w: number,
	h: number,
	values: number[],
	history: number[][]
) {
	const left = w * 0.075;
	const width = w - left * 2;
	const paint = gradient(ctx, left, left + width, spectrum);
	const layers = [...history.slice(-10), values];
	layers.forEach((frame, i) => {
		const depth = (layers.length - i - 1) / 10;
		const inset = width * depth * 0.115;
		const base = h * (0.72 - depth * 0.44);
		const rise = h * (0.51 - depth * 0.18);
		const line = new Path2D();
		for (let n = 0; n <= 68; n++) {
			const t = n / 68;
			const x = left + inset + t * (width - inset * 2);
			const crest = base - curveAt(frame, t) * rise;
			if (!n) line.moveTo(x, crest);
			else line.lineTo(x, crest);
		}
		const fill = new Path2D(line);
		fill.lineTo(left + width - inset, base);
		fill.lineTo(left + inset, base);
		fill.closePath();
		ctx.fillStyle = paint;
		ctx.globalAlpha = 0.018 + (1 - depth) * 0.042;
		ctx.fill(fill);
		ctx.globalAlpha = 0.16 + (1 - depth) * 0.72;
		ctx.lineWidth = depth ? 1.05 : 2;
		ctx.strokeStyle = paint;
		ctx.stroke(line);
	});
	ctx.globalAlpha = 1;
}

function drawPrism(
	ctx: CanvasRenderingContext2D,
	w: number,
	h: number,
	values: number[],
	history: number[][]
) {
	const size = Math.min(w, h);
	const radius = size * 0.43;
	const x = w / 2;
	const y = h / 2;
	const paint = gradient(ctx, x - radius, x + radius, spectrum);
	const layers = [history.at(-8), history.at(-4), history.at(-2), values];
	layers.forEach((frame, i) => {
		if (!frame) return;
		const scale = 0.7 + i * 0.1;
		ctx.beginPath();
		for (let n = 0; n <= 80; n++) {
			const angle = (n * 2 * Math.PI) / 80 - Math.PI / 2;
			const position = n / 10;
			const left = frame[Math.floor(position) % 8];
			const t = position % 1;
			const v = left + (frame[Math.ceil(position) % 8] - left) * t * t * (3 - 2 * t);
			const r = scale * radius * (0.27 + v * 0.73);
			const pointX = x + Math.cos(angle) * r;
			const pointY = y + Math.sin(angle) * r;
			if (!n) ctx.moveTo(pointX, pointY);
			else ctx.lineTo(pointX, pointY);
		}
		ctx.closePath();
		ctx.fillStyle = paint;
		ctx.globalAlpha = 0.055 + i * 0.04;
		ctx.fill();
		ctx.strokeStyle = paint;
		ctx.lineWidth = 1 + i * 0.25;
		ctx.globalAlpha = 0.25 + i * 0.2;
		ctx.stroke();
	});
	ctx.globalAlpha = 1;
}

function drawHistory(ctx: CanvasRenderingContext2D, w: number, h: number, frames: number[][]) {
	const left = w * 0.065;
	const width = w - left * 2;
	const center = h / 2;
	ctx.fillStyle = '#a7b3d358';
	ctx.fillRect(left, center - 0.5, width, 1);
	if (frames.length < 2) return;
	for (let channel = 0; channel < 2; channel++) {
		const paint = gradient(ctx, left, left + width, channel ? warm : cool);
		const line = new Path2D();
		const start = left + (width * (traceLength - frames.length)) / (traceLength - 1);
		frames.forEach((frame, i) => {
			const x = start + (i * width) / (traceLength - 1);
			const y = center + (channel ? 1 : -1) * Math.pow(frame[channel], 1.6) * h * 0.41;
			if (!i) line.moveTo(x, y);
			else line.lineTo(x, y);
		});
		const fill = new Path2D(line);
		fill.lineTo(w - left, center);
		fill.lineTo(start, center);
		fill.closePath();
		ctx.fillStyle = paint;
		ctx.globalAlpha = 0.23;
		ctx.fill(fill);
		ctx.strokeStyle = paint;
		ctx.globalAlpha = 0.27;
		ctx.lineWidth = 5;
		ctx.stroke(line);
		ctx.globalAlpha = 0.95;
		ctx.lineWidth = 1.5;
		ctx.stroke(line);
	}
	ctx.globalAlpha = 1;
}

export function visualizerCanvas(canvas: HTMLCanvasElement, mode: VisualizerStyle) {
	const ctx = canvas.getContext('2d');
	if (!ctx) return;

	let width = 0;
	let height = 0;
	let raf = 0;
	let until = 0;
	let previous = 0;
	let target: number[] = [];
	let shown: number[] = [];
	let history: number[][] = [];

	function draw() {
		if (!ctx || !width || !height) return;
		ctx.clearRect(0, 0, width, height);
		if (!shown.length) return;
		switch (mode) {
			case 'spectrum':
			case 'mirror':
				drawBank(ctx, width, height, shown, mode === 'mirror');
				break;
			case 'radial':
				drawRadial(ctx, width, height, shown);
				break;
			case 'aurora':
				drawRibbons(ctx, width, height, shown, history);
				break;
			case 'prism':
				drawPrism(ctx, width, height, shown, history);
				break;
			case 'history':
				drawHistory(ctx, width, height, [...history, shown]);
				break;
			case 'stereo':
				drawStereo(ctx, width, height, shown);
		}
	}

	function animate(now: number) {
		raf = 0;
		const elapsed = Math.min(50, Math.max(1, now - previous));
		previous = now;
		shown = shown.map((value, i) => {
			const next = target[i];
			const timeConstant = next > value ? 38 : 105;
			return value + (next - value) * (1 - Math.exp(-elapsed / timeConstant));
		});
		draw();
		if (now < until) raf = requestAnimationFrame(animate);
	}

	function clear() {
		cancelAnimationFrame(raf);
		raf = until = 0;
		shown = target = [];
		history = [];
		draw();
	}

	const resize = new ResizeObserver(([entry]) => {
		({ width, height } = entry.contentRect);
		if (!width || !height) return;
		const scale = Math.min(2, window.devicePixelRatio || 1);
		canvas.width = Math.max(1, Math.round(width * scale));
		canvas.height = Math.max(1, Math.round(height * scale));
		ctx.setTransform(canvas.width / width, 0, 0, canvas.height / height, 0, 0);
		draw();
	});
	resize.observe(canvas);

	return {
		sample(frame: Frame, reducedMotion: boolean) {
			const values =
				mode === 'stereo' || mode === 'history'
					? frame.levels
					: frame.bands?.map((value) => value / 255);
			if (!values) return;
			if (target.length && (mode === 'aurora' || mode === 'prism' || mode === 'history')) {
				history.push(target);
				const limit = mode === 'history' ? traceLength - 1 : 10;
				if (history.length > limit) history.shift();
			}
			target = values;
			if (!shown.length || reducedMotion) {
				cancelAnimationFrame(raf);
				raf = 0;
				shown = values;
				draw();
			} else {
				const now = performance.now();
				until = now + 210;
				if (!raf) {
					previous = now;
					raf = requestAnimationFrame(animate);
				}
			}
		},
		clear,
		destroy() {
			resize.disconnect();
			clear();
		}
	};
}
