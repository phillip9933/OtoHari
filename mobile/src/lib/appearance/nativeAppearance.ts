import { registerPlugin } from '@capacitor/core';
import type { AppLanguage, LanguageChoice } from '../i18n';

export type AndroidLanguage = { choice: LanguageChoice; effective: AppLanguage };
export type AndroidWebViewInfo = { packageName?: string; versionName?: string };
export const androidAppearance = registerPlugin<{
	setBackground(options: { color: string }): Promise<void>;
	getWebViewInfo(): Promise<AndroidWebViewInfo>;
	getLanguage(): Promise<AndroidLanguage>;
	setLanguage(options: { choice: LanguageChoice }): Promise<AndroidLanguage>;
}>('DNAppearance');
