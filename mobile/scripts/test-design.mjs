import assert from 'node:assert/strict';
import { chromium } from '@playwright/test';

const browser = await chromium.launch({ executablePath: process.env.CHROMIUM });
try {
	const page = await browser.newPage();
	const errors = [];
	page.on('pageerror', (error) => errors.push(error.message));
	page.on('requestfailed', (request) => errors.push(request.url()));
	await page.goto(new URL('../../design/index.html#controls', import.meta.url).href);
	await page.evaluate(() => document.fonts.ready);
	const control = (selector) => page.locator(selector);
	assert.equal(await control('#theme').inputValue(), 'Light');
	for (const selector of ['.phone .primary', 'nav [aria-current]']) {
		const face = await control(selector).evaluate((el) => {
			const { backgroundColor, color, borderTopWidth } = getComputedStyle(el);
			return [backgroundColor, color, borderTopWidth];
		});
		assert.deepEqual(face, ['rgb(184, 239, 100)', 'rgb(25, 25, 23)', '0px']);
	}
	const sort = control('#sort-choice');
	await sort.selectOption('Artist');
	assert.equal(await control('#sort-state').textContent(), 'Sorted by artist');
	await control('#autoplay').click();
	assert.equal(await control('#autoplay').isChecked(), false);
	assert.ok(await control('#all').evaluate((el) => el.indeterminate));
	await control('#all').click();
	assert.equal(await control('.pick:checked').count(), 3);
	await control('#add').click();
	assert.ok(await control('#add').isDisabled());
	await control('#compact').check();
	await control('#overflow').click();
	assert.ok(await control('#narrow-download').isVisible());
	await page.keyboard.press('Escape');
	assert.ok(await control('#more-items').isHidden());
	assert.ok(await control('#overflow').evaluate((el) => document.activeElement === el));
	await control('#compact').uncheck();
	for (const width of [320, 390, 1280]) {
		await page.setViewportSize({ width, height: 844 });
		for (const theme of await control('#theme option').allTextContents()) {
			await control('#gallery-theme').selectOption(theme);
			assert.equal(await control('#theme').inputValue(), theme);
			for (const mode of ['docked', 'floating', 'compact']) {
				await control('#dock-mode').selectOption(mode);
				const dock = control('#dock-example');
				assert.equal(await dock.locator('nav button:visible').count(), mode === 'compact' ? 1 : 5);
				assert.ok(await dock.evaluate((el) => el.scrollWidth <= el.clientWidth + 1));
				for (const button of await dock.locator('button:visible').all()) {
					const { width, height } = await button.boundingBox();
					assert.ok(width >= 44 && height >= 44);
				}
			}
			await control('#dock-example nav [aria-current]').click();
			assert.equal(await control('#dock-mode').inputValue(), 'floating');
			await control('#dock-mode').selectOption('');
			const problems = await page.evaluate(() => {
				const issues = [];
				if (document.documentElement.scrollWidth > innerWidth) issues.push('page overflow');
				for (const row of document.querySelectorAll('.command-row, .actions, .top, .end')) {
					const buttons = [...row.querySelectorAll('button')].filter((el) => el.offsetWidth);
					if (
						buttons.length > 4 ||
						new Set(buttons.map((el) => el.offsetTop)).size > 1 ||
						row.scrollWidth > row.clientWidth + 1
					)
						issues.push(row.className);
				}
				for (const el of document.querySelectorAll('button,select')) {
					if (
						el.offsetWidth &&
						(el.offsetWidth < 44 || el.offsetHeight < 44 || el.scrollWidth > el.clientWidth + 1)
					)
						issues.push(el.outerHTML);
				}
				return issues;
			});
			assert.deepEqual(problems, [], theme + ' at ' + width + 'px — ' + problems.join(', '));
		}
	}
	assert.deepEqual(errors, []);
	console.log('Design examples passed at phone and desktop widths.');
} finally {
	await browser.close();
}
