import { registerPlugin } from '@capacitor/core';
import type { AppLanguage, LanguageChoice } from '../i18n';

export type AndroidLanguage = { choice: LanguageChoice; effective: AppLanguage };
export const androidAppearance = registerPlugin<{
	setBackground(options: { color: string }): Promise<void>;
	getLanguage(): Promise<AndroidLanguage>;
	setLanguage(options: { choice: LanguageChoice }): Promise<AndroidLanguage>;
}>('DNAppearance');
