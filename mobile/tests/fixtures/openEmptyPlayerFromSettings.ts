import { expect, type Page } from '@playwright/test';

export async function openEmptyPlayerFromSettings(page: Page) {
	await page.getByRole('button', { name: 'Back', exact: true }).click();
	await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible();
	const main = (await page.getByRole('main').boundingBox())!;
	const x = main.x + main.width / 2;
	await page.mouse.move(x, main.y + main.height * 0.78);
	await page.mouse.down();
	await page.mouse.move(x, main.y + main.height * 0.28, { steps: 5 });
	await page.mouse.up();
	await expect(page.getByRole('heading', { name: 'Nothing playing' })).toBeVisible();
}
