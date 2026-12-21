import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { runInNewContext } from 'node:vm'

// Exercise the native reader scripts with read-only storage scoped to the fixture.
// No real WebView or user data.
const scope = ['https://example.invalid/dn', 'user/"a']
const boardKey = (owner) => 'dn.mobile.boards.v2.' + JSON.stringify(owner)
const oldKey = (page) => 'dn.mobile.layout.v1.' + JSON.stringify([...scope, page])
const registry = 'otohari.discover.registry.' + scope[0]

const source = readFileSync(new URL('../android/listening/src/legacy/java/app/otohari/listening/EarlierPinReader.kt', import.meta.url), 'utf8')
const script = source.split('internal fun earlierHomeScript')[1].split('"""')[1]
  .replace('$scope', () => JSON.stringify(scope))
const options = { location: { origin: 'https://localhost' } }

test('ignore pages outside the original app origin', () => {
  assert.equal(runInNewContext(script, { location: { origin: 'https://different.invalid' } }), null)
})

const sectionsScript = source.split('internal fun earlierSectionsScript')[1].split('"""')[1]
const boardScript = library => sectionsScript.replace('$library', String(library))
  .replace('$scope', () => JSON.stringify(scope))
const discoverScript = boardScript(false)

test('1.8 interface recovery reads only shared appearance and this listener’s startup preferences', () => {
  const start = 'dn.mobile.start-screen.v1.' + JSON.stringify(scope)
  const mini = 'dn.mobile.mini-player.v1.' + JSON.stringify(scope)
  const newer = 'dn.mobile.interface.v2'
  const older = 'dn.mobile.interface.v1'
  const style = JSON.stringify({ keepScreenOn: true })
  const buttons = JSON.stringify({ before: 'previous', after: 'next' })
  const data = new Map()
  const localStorage = {
    getItem(key) {
      assert.ok([newer, older, start, mini].includes(key), 'unexpected account or key')
      if (key === older) assert.ok(!data.has(newer), 'v2 takes precedence')
      return data.get(key) ?? null
    }
  }
  const settings = source.split('internal fun earlierInterfaceScript')[1].split('"""')[1]
    .replace('$scope', () => JSON.stringify(scope))
  const recover = () => JSON.parse(runInNewContext(settings, { ...options, localStorage })[0])
  assert.equal(runInNewContext(settings, { location: { origin: 'https://different.invalid' } }), null)
  assert.deepEqual(recover(), [true, '', '', '', false])
  data.set(older, style)
  assert.deepEqual(recover(), [true, style, '', '', true])
  data.set(newer, '{}')
  data.set(start, 'library')
  data.set(mini, buttons)
  assert.deepEqual(recover(), [false, '{}', 'library', buttons, false])
  data.set(mini, 'x'.repeat(4097))
  assert.deepEqual(recover(), [false, '{}', 'library', '', false])
})

function read(storage, discover = false) {
  const allowed = [boardKey(scope), registry, ...(discover ? [oldKey('discover')] : [oldKey('home'), oldKey('library')])]
  const localStorage = Object.freeze({
    getItem(key) {
      assert.ok(allowed.includes(key), 'unexpected account or key')
      return storage.get(key) ?? null
    }
  })
  return runInNewContext(discover ? discoverScript : script, { localStorage, ...options })
}

const id = 'library-filter-ccc00001-a312-4fec-91c3-234560000000'
const hidden = id + '2'
const filter = { id, kind: 'songs', name: 'Rated', rating: 4, formats: ['flac'] }
const artists = { id: 'library-artists', title: 'Artists', preview: false }
const home = [{ ...artists, display: { columns: 3, extra: 'PRIVATE' } }, { id }]
const library = [{ id: 'library-tracks' }, { id, title: 'PRIVATE' }, { id: hidden }]
const board = {
  layouts: { home, library, discover: [{ title: 'PRIVATE' }] },
  initialHidden: { library: [hidden] },
  filters: [filter, { id: hidden, name: 'PRIVATE' }, { id: 'unplaced', name: 'PRIVATE' }]
}
const storageFor = (value) => new Map([[boardKey(scope), JSON.stringify(value)]])

test('Library uses only this listener’s built-in display fields and honors an empty newer layout', () => {
  const storage = new Map([[boardKey([scope[0], 'other']), JSON.stringify(board)]])
  const localStorage = { getItem(key) {
    assert.ok([boardKey(scope), oldKey('library')].includes(key), 'unexpected account or key')
    return storage.get(key) ?? null
  }}
  const load = () => runInNewContext(boardScript(true), { localStorage, ...options })
  assert.equal(load().length, 0)
  storage.set(oldKey('library'), JSON.stringify([artists]))
  assert.deepEqual(JSON.parse(load()[0]).sections, [artists])
  const custom = { ...artists, title: 'My bands', display: { layout: 'list', rows: 4, url: 'PRIVATE' } }
  storage.set(boardKey(scope), JSON.stringify({ ...board, layouts: { home, library: [custom, ...library] } }))
  const raw = load()[0]
  assert.ok(!raw.includes('PRIVATE'))
  assert.deepEqual(JSON.parse(raw), { modern: false, hidden: [hidden], sections: [
    { ...artists, title: 'My bands', display: { layout: 'list', rows: 4 } },
    {id: 'library-tracks'}, {id}, {id: hidden}
  ] })
  storage.set(boardKey(scope), JSON.stringify({layouts: {library: []}, filters: []}))
  assert.deepEqual(JSON.parse(load()[0]).sections, [])
  storage.set(boardKey(scope), JSON.stringify({layouts: {library: Array(193).fill(artists)}}))
  assert.equal(load(), null)
})

test('Home stays within the listener and server, falling back per page', () => {
  const storage = new Map()
  storage.set(boardKey([scope[0], 'other']), JSON.stringify(board))
  storage.set(boardKey(['https://example.invalid', scope[1]]), JSON.stringify(board))
  assert.equal(read(storage).length, 0)
  storage.set(oldKey('home'), JSON.stringify([{ id: 'library-albums' }]))
  storage.set(oldKey('library'), JSON.stringify(library))
  const entry = () => JSON.parse(read(storage)[0])
  assert.equal(entry().modern, false)
  storage.set(registry, '3.2')
  storage.set(boardKey(scope), JSON.stringify({ ...board, layouts: { library } }))
  assert.equal(entry().layouts.home[0].id, 'library-albums')
  assert.deepEqual(entry().filters, [filter])
  storage.set(boardKey(scope), JSON.stringify(board))
  assert.equal(entry().modern, true)
  assert.deepEqual(entry().layouts.home[0], { ...artists, display: { columns: 3 } })
  assert.equal(entry().layouts.library[2].hidden, true)
  assert.deepEqual(entry().filters, [filter])
  assert.ok(!read(storage)[0].includes('PRIVATE'))
})

test('restore inherited visibility only when no explicit layout exists', () => {
  const initialHidden = { home: ['library-recently-played'], discover: ['discover-genre_list'] }
  const boards = { layouts: {}, filters: [], initialHidden }
  const store = storageFor(boards)
  const home = () => JSON.parse(read(store)[0])
  const discover = () => JSON.parse(read(store, true)[0])
  const visible = (rows, hidden) => rows.map(row => row.id).filter(id => !hidden.includes(id))
  assert.deepEqual(visible(home().layouts.home, home().initialHidden.home), ['library-recently-added', 'discover-top_picks'])
  assert.deepEqual(visible(discover().sections, discover().hidden),
    ['discover-top_picks', 'discover-because_you_listen_to', 'discover-fresh_releases'])
  store.set(registry, '3.2')
  assert.deepEqual(visible(home().layouts.home, home().initialHidden.home), ['library-recently-added', 'discover-weekly_set'])
  assert.deepEqual(visible(discover().sections, discover().hidden),
    ['discover-weekly_set', 'discover-new_from_your_artists', 'discover-gaps_in_your_artists',
      'discover-from_your_shelves', 'discover-sound_bench', 'discover-daily_mixes', 'discover-radio_sections'])
  store.set(oldKey('home'), JSON.stringify([artists]))
  store.set(oldKey('discover'), JSON.stringify([{id: 'discover-later'}]))
  assert.deepEqual(home().layouts.home, [artists])
  assert.deepEqual(discover().sections, [{id: 'discover-later'}])
  store.set(boardKey(scope), JSON.stringify({...boards, layouts: {home: [], discover: []}}))
  assert.deepEqual(home().layouts.home, [])
  assert.deepEqual(discover().sections, [])
  const untouched = storageFor({...boards, initialHidden: {home: [], discover: ['discover-later']}})
  assert.equal(read(untouched).length, 0)
  assert.equal(read(untouched, true).length, 0)
})

test('keep ambiguous filters detectable without dropping individual rules', () => {
  const storage = storageFor({ ...board, filters: [filter, { ...filter, futureRule: 'PRIVATE' }] })
  assert.deepEqual(JSON.parse(read(storage)[0]).filters, [filter, { id }])
})

test('reject invalid, oversized or deeply nested saves', () => {
  for (const overrides of [
    { layouts: { home: 'bad' } }, { filters: {} },
    { layouts: { home: Array(193).fill(artists) } },
    { layouts: { home: [{ id, title: 'x'.repeat(65537) }] } },
    { filters: [{ id, query: [[[[[1]]]]] }] }
  ]) {
    assert.equal(read(storageFor({ ...board, ...overrides })), null)
  }
  assert.equal(read(new Map([[boardKey(scope), 'x'.repeat(2097153)]])), null)
  assert.throws(() => read(new Map([[boardKey(scope), '{']])), { name: 'SyntaxError' })
})

const pinSource = source.split('internal fun earlierPinScript')[1].split('"""')[1]
  .replace('$scope', () => JSON.stringify(scope))
const pinReader = pinSource.replace('$playlistsOnly', 'false')
const pinContext = options

test('review only this listener’s smart definitions, including lists without pins', () => {
  const suffix = JSON.stringify(scope)
  const pins = 'dn.mobile.home-pins.v1.' + suffix
  const prefix = 'dn.mobile.smart-playlists.v1.' + suffix + '.'
  const id = 'smart-ab000000-0000-0000-0000-000000000001'
  const key = prefix + id
  const storage = new Map([
    [key + '.matches', 'PRIVATE'],
    [prefix + 'other', 'PRIVATE'],
    [key.replace('example.invalid/dn', 'example.invalid/other'), 'PRIVATE'],
    [key.replace('user', 'other'), 'PRIVATE']
  ])
  const localStorage = {
    get length() { return storage.size },
    key(i) { return [...storage.keys()][i] },
    getItem(k) {
      const value = storage.get(k)
      assert.notEqual(value, 'PRIVATE')
      return value ?? null
    }
  }
  function review() {
    const result = runInNewContext(pinReader, { ...pinContext, localStorage })
    return result.length ? JSON.parse(result[0]) : undefined
  }
  assert.equal(review(), undefined)
  const item = { id, name: 'Old songs', order: 'desc', sort: 'artist', limit: 50,
    kind: 'songs', rating: 4, ratingMode: 'at_most', minPlays: 0, yearTo: 1989 }
  const read = value => {
    storage.set(key, JSON.stringify(value))
    return review().smartLists[0]
  }
  assert.deepEqual(read(item).rules, {match: 'all', rules: [
    {field: 'rating', op: 'atMost', value: 4}, {field: 'year', op: 'atMost', value: 1989},
    {field: 'plays', op: 'atLeast', value: 0}
  ]})
  assert.deepEqual(review().pins, [])
  const rules = {match: 'any', rules: [{field: 'favorite', op: 'is', value: true}]}
  assert.deepEqual(read({...item, rules}).rules, rules)
  assert.equal(read({...item, id: 'smart-other'}), null)
  assert.equal(read({...item, futureRule: 'new'}), null)
  const filters = {q: 'Live', sort: 'album', order: 'asc', formats: ['flac'], formatMode: 'without'}
  const trackFilter = {filters, availability: 'all'}
  const saved = read({...item, rules, trackFilter})
  assert.equal(saved.sort, 'album')
  assert.deepEqual(saved.rules.rules, [{field: 'query', op: 'contains', value: 'Live'},
    {field: 'format', op: 'isNot', value: ['flac']}])
  assert.equal(read({...item, trackFilter: {...trackFilter, availability: 'offline'}}), null)
  assert.equal(read({...item, trackFilter: {...trackFilter, filters: {...filters, smart: rules}}}), null)
  storage.set(pins, JSON.stringify({pins: [{id, kind: 'smart', title: 'Old'}], mixes: [], smartLists: [item]}))
  storage.set(key, 'invalid')
  assert.deepEqual(review().smartLists, [null])
  assert.equal(review().pins[0].id, id)
  storage.set(key, '['.repeat(100) + ']'.repeat(100))
  assert.deepEqual(review().smartLists, [null])
})

test('automatic recovery reads only this profile’s pinned playlist definitions and drops artwork URLs', () => {
  const readPins = pinSource.replace('$playlistsOnly', 'true')
  const context = pinContext
  const suffix = JSON.stringify(scope)
  const key = 'dn.mobile.home-pins.v1.' + suffix
  const id = 'smart-ab000000-0000-0000-0000-000000000001'
  const smart = 'dn.mobile.smart-playlists.v1.' + suffix + '.' + id
  const playlist = { id: 'p', kind: 'playlist', title: 'Road' }
  const local = { id, kind: 'smart', title: 'One' }
  const dn = { id: 's', kind: 'dn-smart', title: 'Weekly' }
  const storage = new Map([
    [key, JSON.stringify({ pins: [{ ...playlist, art: 'private' }, { kind: 'track', title: 'private' }, local, dn],
      mixes: ['private'], lastTracks: { id: 'private' } })],
    [smart, JSON.stringify({ id, kind: 'songs', name: 'One', limit: 25, favorites: true })],
    [key.replace('user', 'other'), 'PRIVATE'], [key.replace('example.invalid/dn', 'example.invalid/other'), 'PRIVATE'],
    [smart + '.matches', 'PRIVATE'], [smart + '2', 'PRIVATE'], [smart.replace('user', 'other'), 'PRIVATE']
  ])
  const localStorage = {
    get length() { assert.fail('Automatic recovery must not enumerate storage') },
    key() { assert.fail('Unexpected key scan') },
    getItem(k) {
      assert.ok(k === key || k === smart)
      return storage.get(k) ?? null
    }
  }
  const read = () => runInNewContext(readPins, { ...context, localStorage })
  const data = JSON.parse(read()[0])
  assert.deepEqual(data.pins, [playlist, local, dn])
  assert.deepEqual(data.mixes, [])
  assert.deepEqual(data.smartLists.map(list => list.id), [id])
  assert.ok(!JSON.stringify(data).includes('private'))
  // 1.8 allowed saving a sorted slice of the library before adding any rule.
  for (const match of ['all', 'any']) {
    const rules = {match, rules: []}
    const newest = {id, name: 'Newest', sort: 'date_added', order: 'desc', limit: 2, rules}
    storage.set(smart, JSON.stringify({...newest, kind: 'songs', query: '', favorites: false,
      rating: 0, ratingMode: 'at_least', formats: [], formatMode: 'with'}))
    assert.deepEqual(JSON.parse(read()[0]).smartLists, [newest])
    storage.set(smart, JSON.stringify({...newest, futureCondition: 'unknown'}))
    assert.deepEqual(JSON.parse(read()[0]).smartLists, [null])
  }
  const artist = {field: 'artist', op: 'is', value: 'Satie'}
  const album = {field: 'album', op: 'isNot', value: 'Live'}
  const year = {field: 'year', op: 'atLeast', value: '1999'}
  const group = {match: 'any', rules: [artist, {match: 'all', rules: [album, year]}]}
  const project = (rules, extra = {}) => {
    const trackFilter = {availability: 'all', filters: {smart: rules, ...extra}}
    storage.set(smart, JSON.stringify({id, name: 'One', limit: 25, trackFilter}))
    return JSON.parse(read()[0]).smartLists[0]
  }
  const expected = {match: 'any', rules: [artist, {match: 'all', rules: [album, {...year, value: 1999}]}]}
  assert.deepEqual(project(group).rules, expected)
  assert.deepEqual(project(group, {rating: 4}).rules, {match: 'all', rules: [
    {field: 'rating', op: 'atLeast', value: 4}, expected
  ]})
  for (const bad of [
    {...artist, op: 'startsWith'}, {...artist, future: true}, {...artist, field: 'availability'},
    {...album, field: 'genre'}, {...year, value: '1999?'}, {match: 'any', rules: []}
  ]) {
    assert.equal(project({match: 'all', rules: [artist, bad]}, {rating: 4}), null)
  }
  storage.set(key, JSON.stringify({ pins: [local, local, { ...local, id: id + '.matches' }] }))
  assert.equal(JSON.parse(read()[0]).smartLists.length, 1)
  storage.set(key, JSON.stringify({ pins: [playlist, dn] }))
  assert.deepEqual(JSON.parse(read()[0]).smartLists, [])
  storage.set(key, '{}')
  assert.equal(read(), null)
  storage.delete(key)
  assert.equal(read().length, 0)
})
