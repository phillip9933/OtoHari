import { expect, test } from '@playwright/test';

test('opens sign-in on an engine without Object.hasOwn', async ({ page }) => {
	await page.addInitScript(() => { Reflect.deleteProperty(Object, 'hasOwn'); });
	await page.goto('/');
	await expect(page.getByLabel('Server address')).toBeVisible();
	await expect(page.locator('#startup-help')).toHaveCount(0);
});

test('shows recovery instructions when the UI bundle cannot load', async ({ page }) => {
	await page.route('**/assets/*.js', (route) => route.abort());
	await page.goto('/');
	await expect(page.getByText('OtoHari couldn’t start')).toBeVisible({ timeout: 10000 });
	await expect(page.locator('#startup-engine')).toContainText('Chromium');
});
