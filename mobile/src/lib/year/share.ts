import { Capacitor } from '@capacitor/core';
import { downloadFile, nativeDocuments } from '../documentFiles';
import { uiText } from '../i18n';
import type { YearReview } from './review';

const width = 1080;
const height = 1920;
const ink = '#211932';
const paper = '#fff4e0';
const lime = '#dcff6a';
const orchid = '#b5a1ff';
const mono = 'ui-monospace, monospace';
const sans = 'system-ui, sans-serif';

// Keep the full-resolution poster independent of the viewport, remote covers and account details.
function poster(review: YearReview) {
	const canvas = document.createElement('canvas');
	canvas.width = width;
	canvas.height = height;
	const ctx = canvas.getContext('2d', { alpha: false });
	if (!ctx) throw new Error(uiText('Could not create the recap image.'));
	const g = ctx;
	const locale = document.documentElement.lang || navigator.language;
	const number = new Intl.NumberFormat(locale);
	const segmenter =
		typeof Intl.Segmenter === 'function'
			? new Intl.Segmenter(locale, { granularity: 'grapheme' })
			: null;

	function panel(color: string, y: number, h: number) {
		g.fillStyle = color;
		g.fillRect(0, y, width, h);
	}
	function line(x: number, y: number, length: number, color: string) {
		g.fillStyle = color;
		g.fillRect(x, y, length, 2);
	}
	function text(
		value: string,
		x: number,
		y: number,
		size: number,
		max: number,
		weight: number,
		color: string,
		family = sans
	) {
		g.font = `${weight} ${size}px ${family}`;
		g.fillStyle = color;
		let label = value.slice(0, 240).replace(/\s+/g, ' ').trim();
		if (g.measureText(label).width > max) {
			const chars = segmenter
				? Array.from(segmenter.segment(label), (s) => s.segment)
				: Array.from(label);
			let start = 0;
			let end = chars.length;
			while (start < end) {
				const middle = Math.ceil((start + end) / 2);
				if (g.measureText(chars.slice(0, middle).join('') + '…').width <= max) start = middle;
				else end = middle - 1;
			}
			label = chars.slice(0, start).join('').trimEnd() + '…';
		}
		g.fillText(label, x, y);
	}
	function stat(value: number, x: number, y: number, size: number, max: number) {
		const label = number.format(value);
		g.font = `800 ${size}px ${sans}`;
		const fitted = Math.min(
			size,
			Math.floor((size * max) / Math.max(1, g.measureText(label).width))
		);
		text(label, x, y, fitted, max, 800, ink);
	}

	panel(ink, 0, 600);
	g.save();
	g.beginPath();
	g.rect(0, 0, width, 600);
	g.clip();
	g.translate(930, 265);
	g.rotate(-0.58);
	// Offset elliptical grooves give the sleeve a folded, three-dimensional edge.
	for (let i = 0; i < 28; i++) {
		g.beginPath();
		g.ellipse(i * 2.3, i * 4.5, 292 - i * 5.8, 358 - i * 7.4, 0, 0, Math.PI * 2);
		g.strokeStyle = i % 7 === 0 ? lime : i < 15 ? orchid : '#ff9e92';
		g.lineWidth = i % 7 === 0 ? 6 : 3;
		g.stroke();
	}
	g.restore();
	text('OtoHari', 62, 96, 44, 470, 750, paper);
	line(64, 132, 420, '#5c5269');
	text(uiText('Your Year'), 56, 354, 83, 610, 750, paper);
	text(String(review.year), 45, 538, 205, 665, 850, lime);

	panel(lime, 600, 460);
	const showMinutes = review.listened_ms > 0 || review.plays === 0;
	text(
		uiText(showMinutes ? 'Estimated listening minutes' : 'Song plays'),
		64,
		685,
		37,
		947,
		600,
		ink
	);
	stat(showMinutes ? Math.round(review.listened_ms / 60000) : review.plays, 54, 862, 188, 951);
	line(65, 901, 950, '#8fa542');
	stat(showMinutes ? review.plays : review.days_played, 62, 981, 65, 420);
	text(uiText(showMinutes ? 'Song plays' : 'Listening days'), 64, 1027, 31, 425, 550, ink);
	stat(
		review.longest_streak?.days ?? (showMinutes ? review.days_played : review.artists),
		549,
		981,
		65,
		450
	);
	text(
		uiText(
			review.longest_streak ? 'Longest streak (days)' : showMinutes ? 'Listening days' : 'Artists'
		),
		551,
		1027,
		31,
		466,
		550,
		ink
	);

	panel(paper, 1060, 695);
	const songs = review.top_songs.slice(0, 5);
	const entries = songs.length ? songs : review.top_artists.slice(0, 5);
	const months = review.months.slice(0, 12);
	const rankingTitle = songs.length ? 'Top songs' : 'Top artists';
	text(
		uiText(entries.length ? rankingTitle : months.length ? 'Monthly listening' : 'Listening days'),
		62,
		1151,
		51,
		952,
		750,
		ink
	);
	if (entries.length) {
		entries.forEach((item, i) => {
			const y = 1177 + i * 111;
			line(65, y, 950, '#d2c7bf');
			text(number.format(i + 1), 66, y + 67, 38, 88, 600, '#6b4a87', mono);
			text(item.name, 150, y + 49, 42, 860, 700, ink);
			const credit = 'artist_name' in item ? item.artist_name : undefined;
			if (credit) text(credit, 152, y + 89, 31, 858, 450, '#574d5f');
		});
	} else if (months.length) {
		const peak = Math.max(1, ...months);
		const month = new Intl.DateTimeFormat(locale, { month: 'narrow', timeZone: 'UTC' });
		months.forEach((plays, i) => {
			const x = 70 + i * 80;
			const h = Math.round((plays / peak) * 388);
			g.fillStyle = i % 2 ? '#7055a1' : '#9b75c6';
			g.fillRect(x, 1628 - h, 50, h);
			text(month.format(Date.UTC(review.year, i, 15)), x + 4, 1680, 29, 62, 650, ink);
		});
		line(65, 1627, 950, '#a398a0');
	} else {
		stat(review.days_played, 54, 1560, 282, 951);
	}

	panel(orchid, 1755, height - 1755);
	const artist = songs.length ? review.top_artists[0] : undefined;
	text(uiText(artist ? 'Top artist' : 'Artists'), 66, 1814, 29, 945, 600, ink);
	text(artist ? artist.name : number.format(review.artists), 62, 1885, 59, 956, 750, ink);
	return canvas;
}

export async function shareYearReview(
	review: YearReview
): Promise<'opened' | 'shared' | 'saved' | 'cancelled'> {
	// Create the file before yielding so Web Share retains the original tap's activation.
	const png = poster(review).toDataURL('image/png').split(',')[1];
	if (!png) throw new Error(uiText('Could not create the recap image.'));
	if (Capacitor.isNativePlatform()) {
		return (await nativeDocuments.shareYearImage({ year: review.year, png })).outcome;
	}
	const bytes = Uint8Array.from(atob(png), (c) => c.charCodeAt(0));
	const file = new File([bytes], `OtoHari-${review.year}.png`, { type: 'image/png' });
	if (navigator.canShare?.({ files: [file] })) {
		try {
			await navigator.share({ files: [file] });
			return 'shared';
		} catch (err) {
			if (err instanceof DOMException && err.name === 'AbortError') return 'cancelled';
			throw err;
		}
	}
	downloadFile(file, file.name);
	return 'saved';
}
