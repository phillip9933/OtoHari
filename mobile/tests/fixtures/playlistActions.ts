import type { Page } from '@playwright/test';

export async function openPlaylistActions(page: Page) {
	await page.getByRole('button', { name: 'More playlist actions', exact: true }).click();
	return page.getByRole('dialog', { name: 'Playlist actions', exact: true });
}

export async function choosePlaylistAction(page: Page, name: string) {
	const actions = await openPlaylistActions(page);
	await actions.getByRole('button', { name, exact: true }).click();
}
