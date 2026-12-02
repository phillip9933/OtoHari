import { Capacitor } from '@capacitor/core';
import { androidAppearance, type AndroidLanguage } from './appearance/nativeAppearance';
import { fromStore, writable } from 'svelte/store';
import { japaneseText } from './locales/japaneseText';
import de from './locales/de.json' with { type: 'json' };
import es from './locales/es.json' with { type: 'json' };
import fr from './locales/fr.json' with { type: 'json' };
import it from './locales/it.json' with { type: 'json' };
export { japaneseText } from './locales/japaneseText';

const languageNames = {
	en: 'English',
	fr: 'Français',
	es: 'Español',
	de: 'Deutsch',
	it: 'Italiano',
	ja: '日本語'
} as const;
export type AppLanguage = keyof typeof languageNames;
export type LanguageChoice = 'system' | AppLanguage;
export const languageOptions = Object.entries(languageNames);
const translations: Record<Exclude<AppLanguage, 'en' | 'ja'>, Record<string, string>> = {
	de,
	es,
	fr,
	it
};

function isAppLanguage(value: string | null): value is AppLanguage {
	return value !== null && Object.hasOwn(languageNames, value);
}
const key = 'dn.mobile.language.v1';
function savedLanguage(): LanguageChoice {
	try {
		const value = localStorage.getItem(key);
		if (isAppLanguage(value)) return value;
	} catch {
		// Private browsing may make device preferences unavailable.
	}
	return 'system';
}
function deviceLanguage() {
	const preferences = navigator.languages.length ? navigator.languages : [navigator.language];
	return preferences.map((tag) => tag.toLowerCase().split('-')[0]).find(isAppLanguage) ?? 'en';
}

export const languageChoice = writable<LanguageChoice>(savedLanguage());
const active = writable<AppLanguage>('en');
const language = fromStore(active);
const hasNativeLanguage = () =>
	Capacitor.getPlatform() === 'android' && Capacitor.isPluginAvailable('DNAppearance');
let revision = 0;
function apply(
	choice: LanguageChoice,
	effective = choice === 'system' ? deviceLanguage() : choice
) {
	languageChoice.set(choice);
	document.documentElement.lang = effective;
	active.set(effective);
}
function remember(choice: LanguageChoice) {
	try {
		if (choice === 'system') localStorage.removeItem(key);
		else localStorage.setItem(key, choice);
	} catch {
		// A restricted browser can still use the chosen language for this session.
	}
}
function useNative(state: AndroidLanguage) {
	if (
		!state ||
		(state.choice !== 'system' && !isAppLanguage(state.choice)) ||
		!isAppLanguage(state.effective)
	)
		return;
	remember(state.choice);
	apply(state.choice, state.effective);
}
export function applyLanguage() {
	apply(savedLanguage());
	const sync = () => {
		if (!hasNativeLanguage()) {
			apply(savedLanguage());
			return;
		}
		const version = revision;
		void androidAppearance
			.getLanguage()
			.then((state) => {
				if (version === revision) useNative(state);
			})
			.catch(() => {});
	};
	sync();
	window.addEventListener('languagechange', sync);
	window.addEventListener('dn-language-change', sync);
	document.addEventListener('visibilitychange', () => {
		if (!document.hidden) sync();
	});
}
export async function setLanguage(choice: LanguageChoice) {
	const version = ++revision;
	if (hasNativeLanguage()) {
		const state = await androidAppearance.setLanguage({ choice });
		if (version === revision) useNative(state);
	} else {
		remember(choice);
		apply(choice);
	}
}

export function tr(english: string, ja: string) {
	return language.current === 'ja' ? ja : uiText(english);
}
/** Translate app-owned labels only. Music metadata, user labels and DN responses keep their original text. */
export function uiText(english: string) {
	const current = language.current;
	if (current === 'ja') return japaneseText(english);
	if (current === 'en') return english;
	const catalog = translations[current];
	return Object.hasOwn(catalog, english) ? catalog[english] : english;
}

export function uiFormat(message: string, values: Record<string, string | number>) {
	return uiText(message).replace(/\{([a-z]+)\}/g, (token, name: string) =>
		Object.hasOwn(values, name) ? String(values[name]) : token
	);
}
