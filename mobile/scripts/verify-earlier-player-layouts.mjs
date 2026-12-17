import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { chromium } from '@playwright/test'

const script = readFileSync(new URL('../ios/OtoHariCore/Sources/OtoHariMigration/earlier_player_layouts.js', import.meta.url), 'utf8')

test('1.8 layouts stay local to the original account, path and orientation', async t => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME })
  t.after(() => browser.close())
  const page = await browser.newPage()
  await page.route('**/*', route => route.fulfill({
    contentType: 'text/html',
    body: '<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src \'none\'">'
  }))
  await page.goto('https://localhost/')
  const scope = ['https://example.invalid/dn', 'user/"a']
  const read = async (wide = false, offset = 0, owner = scope) =>
    JSON.parse(await page.evaluate(script + '(...' + JSON.stringify([owner, { wide, offset }]) + ')'))
  assert.deepEqual(await read(), { entries: [], more: false })
  const tile = { id: 'player-toggle', title: '', preview: true, buttonColor: '#00aaff', grid: { x: 4, y: 1, w: 4, h: 6 } }
  const active = { version: 3, itemStyles: true, sections: [tile] }
  const named = { version: 3, format: 'droppedneedle-player-layout', sections: [tile] }
  const suffix = JSON.stringify([...scope, 'player'])
  const prefix = 'otohari.player.presets.v1.' + suffix + '.'
  const key = 'dn.mobile.layout.v1.' + suffix
  const entries = {
    [key]: JSON.stringify(active),
    [prefix + 'A']: JSON.stringify(named),
    [prefix + 'B']: '{',
    [prefix + 'C']: JSON.stringify({ ...named, sections: [[[[{}]]]] }),
    [prefix + 'D']: 'x'.repeat(65537),
    [prefix + 'Été']: JSON.stringify(named),
    ['dn.mobile.layout.v1.' + JSON.stringify([...scope, 'player-wide'])]: JSON.stringify({ ...active, version: 5 }),
    ['otohari.player.presets.v1.' + JSON.stringify([...scope, 'player-wide']) + '.Wide']: JSON.stringify(named)
  }
  await page.evaluate(rows => { for (const [key, value] of Object.entries(rows)) localStorage.setItem(key, value) }, entries)
  const first = await read()
  assert.deepEqual(first.entries.map(item => item && [item.name, JSON.parse(item.layout)]), [[null, named], ['A', named], null, null])
  assert.equal(first.more, true)
  const rest = await read(false, 4)
  assert.deepEqual(rest.entries.map(item => item?.name), [undefined, 'Été'])
  assert.equal(rest.more, false)
  assert.deepEqual((await read(true)).entries.map(item => item?.name), [undefined, 'Wide'])
  assert.equal((await read(false, 0, [scope[0], 'other'])).entries.length, 0)
  assert.equal((await read(false, 0, ['https://example.invalid', scope[1]])).entries.length, 0)
  assert.deepEqual(await page.evaluate(() => ({...localStorage})), entries)
})
