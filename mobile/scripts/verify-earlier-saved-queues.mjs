import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { chromium } from '@playwright/test'

// Run with node --test scripts/verify-earlier-saved-queues.mjs. Only the empty local
// page and a synthetic device database in a temporary browser profile are used.
const source = readFileSync(new URL('../ios/OtoHariCore/Sources/OtoHariMigration/earlier_saved_queues.js', import.meta.url), 'utf8')
const scope = ['https://example.invalid/dn', 'listener']
const item = { id: '18a1bb01-cf4b-495f-b769-feb143131e16', name: 'Night drive', count: 5 }
const ids = ['a', 'b', 'c', 'a', 'd']
const songs = [
  { id: 'a', title: 'First', duration: 221.5, replayGainTrackDb: -3 },
  { id: 'b', title: 'Second' }, { id: 'c', title: 'Third' }, { id: 'd', title: 'Fourth' }
]
const snapshot = {
  track_ids: ids, cursor: 3, position_ms: 45321, repeat: 'one',
  shuffle_order: [0, 4, 3, 1, 2], up_next: [0, 1]
}

test('1.8 queue selection reads only the verified owner and allowed metadata', async t => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME })
  t.after(() => browser.close())
  const page = await browser.newPage()
  await page.route('**/*', route => route.fulfill({
    contentType: 'text/html',
    body: '<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src \'none\'">'
  }))
  await page.goto('https://localhost/')
  const read = async (owner, id = '') => {
    const args = JSON.stringify([owner, id])
    return JSON.parse(await page.evaluate('(async () => { return await ' + source + '(...' + args + ') })()'))
  }
  assert.deepEqual(await read(scope), [])
  assert.deepEqual(await page.evaluate(() => indexedDB.databases()), [])

  const seed = data => page.evaluate(({ scope, item, songs, data }) => new Promise((resolve, reject) => {
    const request = indexedDB.open('otohari.device-queues', 1)
    request.onupgradeneeded = () => {
      request.result.createObjectStore('names')
      request.result.createObjectStore('contents')
    }
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const db = request.result
      const tx = db.transaction(['names', 'contents'], 'readwrite')
      const names = tx.objectStore('names')
      names.put(item, [...scope, item.id])
      names.put({ ...item, name: 'Private' }, [scope[0], 'other', item.id])
      names.put(item, [...scope, 'wrong-key'])
      tx.objectStore('contents').put({
        snapshot: data,
        tracks: songs.map(song => ({ ...song, streamUrl: 'https://unused.invalid', artworkUrl: 'file:///unused' }))
      }, [...scope, item.id])
      tx.oncomplete = () => { db.close(); resolve() }
      tx.onabort = () => reject(tx.error)
    }
  }), { scope, item, songs, data })

  await seed(snapshot)
  assert.deepEqual(await read(scope), [item])
  assert.deepEqual(await read(['https://example.invalid', scope[1]]), [])
  await assert.rejects(read([scope[0], 'other'], item.id))
  await assert.rejects(read(scope, 'invalid'))
  const expected = {
    item, ids, cursor: 3, position: 45321, repeat: 'one',
    order: snapshot.shuffle_order, priority: snapshot.up_next, songs
  }
  assert.deepEqual(await read(scope, item.id), expected)
  assert.deepEqual(await read(scope, item.id), expected)
  await seed({ ...snapshot, shuffle_order: [0, 0, 3, 1, 2] })
  await assert.rejects(read(scope, item.id))
  await seed({ ...snapshot, up_next: undefined, shuffle_order: null })
  assert.deepEqual(await read(scope, item.id), { ...expected, order: null, priority: [] })
})
