package app.otohari.listening

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.otohari.core.EarlierPlaybackOwner
import app.otohari.core.EarlierSignIn
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import java.io.ByteArrayInputStream

// Match Capacitor's exact origin. No navigation, native bridge or server-supplied document.
private const val origin = "https://localhost/"
private const val document = """<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src 'none'">"""

// Preserve the exact JSON keys in storage on older WebViews, where literal line
// and paragraph separators in a JavaScript string are syntax errors.
private fun JSONArray.jsLiteral() = toString().replace("\u2028", "\\u2028")
    .replace("\u2029", "\\u2029").replace("<", "\\u003c")

internal fun earlierPinScript(server: String, user: String, playlistsOnly: Boolean = false): String {
    val scope = JSONArray().put(server.trimEnd('/')).put(user).jsLiteral()
    return """
        (() => {
            if (location.origin !== 'https://localhost') return null;
            const playlistsOnly = $playlistsOnly;
            const suffix = JSON.stringify($scope);
            const data = localStorage.getItem('dn.mobile.home-pins.v1.' + suffix);
            if (data !== null && data.length > 2097152) return null;
            const home = data === null ? {pins: [], mixes: []} : JSON.parse(data);
            const shallow = (v, n) => v === null || typeof v !== 'object'
                || (n > 0 && Object.values(v).every(item => shallow(item, n - 1)));
            if (!home || !Array.isArray(home.pins)) return null;
            if (playlistsOnly) {
                if (data === null) return [];
                // Strip links, plans and non-playlist data before crossing the WebView boundary.
                home.pins = home.pins.filter(pin => pin && ['playlist', 'dn-smart', 'smart'].includes(pin.kind)
                    && typeof pin.id === 'string' && typeof pin.title === 'string')
                    .map(({id, title, kind}) => ({id, title, kind}));
            } else if (!Array.isArray(home.mixes) || !shallow(home, 8)) return null;

            // The shipping client stores definitions separately, even for unpinned lists.
            // Project only this listener's definitions. Never read .matches or use its track IDs.
            const prefix = 'dn.mobile.smart-playlists.v1.' + suffix + '.';
            const smartLists = [];
            const known = (row, names) => row && typeof row === 'object' && !Array.isArray(row)
                && Object.keys(row).every(key => names.includes(key));
            const common = ['favorites', 'sort', 'order', 'rating', 'ratingMode', 'formats', 'formatMode'];
            const fields = common.concat(['kind', 'id', 'name', 'limit', 'query', 'rules', 'trackFilter',
                'genre', 'yearFrom', 'yearTo', 'minPlays', 'maxPlays', 'notPlayedDays']);
            // A saved Tracks filter matches these fields locally. DN genre membership,
            // format exclusions and availability can differ, so skip those whole lists.
            function browseGroup(group, depth) {
                if (depth > 7 || !known(group, ['match', 'rules']) || !['all', 'any'].includes(group.match)
                    || !Array.isArray(group.rules) || group.rules.length > 255) return false;
                if (!group.rules.length) return depth === 0 && group.match === 'all';
                return group.rules.every(rule => {
                    if (rule && rule.rules !== undefined) return browseGroup(rule, depth + 1);
                    if (!known(rule, ['field', 'op', 'value']) || typeof rule.value !== 'string'
                        || !rule.value.trim() || rule.value.length > 150) return false;
                    if (rule.field === 'year') {
                        if (!['is', 'atLeast', 'atMost'].includes(rule.op) || !/^[0-9]{1,4}$/.test(rule.value.trim())) return false;
                        rule.value = Number(rule.value);
                        return rule.value > 0;
                    }
                    return ['title', 'artist', 'album'].includes(rule.field) && ['is', 'isNot', 'contains'].includes(rule.op);
                });
            }
            function definition(item, key) {
                if (!known(item, fields) || item.id !== key || (item.kind !== undefined && item.kind !== 'songs')) return null;
                let source = item, rules = item.rules, query = item.query;
                if (item.trackFilter !== undefined) {
                    const filter = item.trackFilter;
                    if (!known(filter, ['filters', 'availability']) || filter.availability !== 'all') return null;
                    source = filter.filters;
                    if (!known(source, common.concat(['q', 'smart']))) return null;
                    if (source.smart !== undefined && !browseGroup(source.smart, 0)) return null;
                    query = source.q;
                    rules = undefined;
                }
                if (rules === undefined) {
                    const leaves = [];
                    const add = (field, op, value) => leaves.push({field, op, value});
                    if (query !== undefined && query !== '') add('query', 'contains', query);
                    if (source.favorites !== undefined && source.favorites !== false) {
                        if (source.favorites !== true) return null;
                        add('favorite', 'is', true);
                    }
                    if (source.rating !== undefined && source.rating !== 0) {
                        if (![undefined, 'at_most', 'at_least'].includes(source.ratingMode)) return null;
                        add('rating', source.ratingMode === 'at_most' ? 'atMost' : 'atLeast', source.rating);
                    }
                    if (source.formats !== undefined) {
                        if (!Array.isArray(source.formats) || ![undefined, 'with', 'without'].includes(source.formatMode)) return null;
                        if (source.formats.length) add('format', source.formatMode === 'without' ? 'isNot' : 'is', source.formats);
                    }
                    if (source.genre !== undefined) add('genre', 'is', source.genre);
                    if (source.yearFrom !== undefined) add('year', 'atLeast', source.yearFrom);
                    if (source.yearTo !== undefined) add('year', 'atMost', source.yearTo);
                    if (source.minPlays !== undefined) add('plays', 'atLeast', source.minPlays);
                    if (source.maxPlays !== undefined) add('plays', 'atMost', source.maxPlays);
                    if (source.notPlayedDays !== undefined) add('lastPlayed', 'olderThan', source.notPlayedDays);
                    // The search, rating and other simple filters apply outside the browse group.
                    const browse = source.smart && source.smart.rules.length ? source.smart : null;
                    if (browse && !leaves.length) rules = browse;
                    else {
                        if (browse) leaves.push(browse);
                        rules = {match: 'all', rules: leaves};
                    }
                }
                if (!shallow(rules, 18)) return null;
                return {id: item.id, name: item.name, limit: item.limit, rules,
                    sort: source.sort === undefined ? 'title' : source.sort,
                    order: source.order === undefined ? 'asc' : source.order};
            }
            // Only manual review needs to discover definitions for unpinned lists.
            const pinned = playlistsOnly ? [...new Set(home.pins.filter(pin => pin.kind === 'smart').map(pin => pin.id))] : null;
            const count = pinned ? pinned.length : localStorage.length;
            let budget = 2097152 - (data || '').length;
            for (let i = 0; i < count; i++) {
                const key = pinned ? prefix + pinned[i] : localStorage.key(i);
                if (!key || !key.startsWith(prefix)) continue;
                const id = key.slice(prefix.length);
                if (!/^smart-[a-z0-9-]{1,64}$/i.test(id)) continue;
                const raw = localStorage.getItem(key);
                if (raw === null) continue;
                budget -= raw.length;
                if (budget < 0) return null;
                try { smartLists.push(definition(JSON.parse(raw), id)); }
                catch (_) { smartLists.push(null); }
            }
            if (data === null && !smartLists.length) return [];
            const payload = JSON.stringify(playlistsOnly ? {pins: home.pins, mixes: [], smartLists}
                : {pins: home.pins, mixes: home.mixes, lastTracks: home.lastTracks, smartLists});
            return payload.length <= 2097152 ? [payload] : null;
        })()
    """.trimIndent()
}

internal fun earlierHomeScript(server: String, user: String): String {
    val scope = JSONArray().put(server.trimEnd('/')).put(user).jsLiteral()
    return """
        (() => {
            if (location.origin !== 'https://localhost') return null;
            const scope = $scope;
            const saved = localStorage.getItem('dn.mobile.boards.v2.' + JSON.stringify(scope));
            if (saved && saved.length > 2097152) return null;
            const board = saved === null ? {layouts: {}, filters: []} : JSON.parse(saved);
            if (!board || !board.layouts || typeof board.layouts !== 'object' || Array.isArray(board.layouts)
                || !Array.isArray(board.filters)) return null;
            const modern = localStorage.getItem('otohari.discover.registry.' + scope[0]) === '3.2';
            const layouts = {}, initialHidden = {}, ids = new Set();
            for (const name of ['home', 'library']) {
                const hidden = (board.initialHidden && board.initialHidden[name]) || [];
                if (!Array.isArray(hidden) || hidden.length > 192 || hidden.some(id => typeof id !== 'string')) return null;
                let rows = board.layouts[name];
                if (rows === undefined) {
                    const old = localStorage.getItem('dn.mobile.layout.v1.' + JSON.stringify(scope.concat(name)));
                    if (old !== null) {
                        if (old.length > 65536) return null;
                        rows = JSON.parse(old);
                    } else {
                        // 1.8 saved inherited visibility before the listener first edited the board.
                        if (name !== 'home') continue;
                        const defaults = ['library-recently-added', 'library-recently-played',
                            modern ? 'discover-weekly_set' : 'discover-top_picks'];
                        if (!defaults.some(id => hidden.includes(id))) continue;
                        rows = defaults.map(id => ({id, title: '', preview: true}));
                    }
                }
                if (!Array.isArray(rows) || rows.length > 192) return null;
                initialHidden[name] = hidden;
                const seen = new Set();
                layouts[name] = rows.map(({id, title, hidden: off, preview, display}) => {
                    if (typeof id !== 'string') throw new Error('Invalid section');
                    if (seen.has(id) || off === true || (id.startsWith('library-filter-') && hidden.includes(id))) return {id, hidden: true};
                    seen.add(id);
                    if (id.startsWith('library-filter-')) ids.add(id);
                    let style;
                    if (display) {
                        const {layout, columns, listColumns, rows, density} = display;
                        style = {layout, columns, listColumns, rows, density};
                    }
                    return {id, title: name === 'home' ? title : undefined, hidden: off, preview, display: style};
                });
            }
            if (!layouts.home && ids.size === 0) return [];
            // Preserve duplicate IDs and reject unsupported filters instead of broadening their rules.
            const allowed = new Set(['kind','id','name','query','favorites','sort','rating','ratingMode','formats','formatMode','artistScope']);
            const filters = board.filters.filter(f => f && ids.has(f.id))
                .map(f => Object.keys(f).every(k => allowed.has(k)) ? f : {id: f.id});
            const result = {layouts, initialHidden, filters, modern};
            const shallow = (v, n) => v === null || typeof v !== 'object'
                || (n > 0 && Object.values(v).every(item => shallow(item, n - 1)));
            if (!shallow(result, 5)) return null;
            const payload = JSON.stringify(result);
            return payload.length <= 65536 ? [payload] : null;
        })()
    """.trimIndent()
}

internal fun earlierInterfaceScript(server: String, user: String): String {
    val scope = JSONArray().put(server.trimEnd('/')).put(user).jsLiteral()
    return """
        (() => {
            if (location.origin !== 'https://localhost') return null;
            const suffix = JSON.stringify($scope);
            const current = localStorage.getItem('dn.mobile.interface.v2');
            const surface = current ?? localStorage.getItem('dn.mobile.interface.v1');
            const start = localStorage.getItem('dn.mobile.start-screen.v1.' + suffix);
            const mini = localStorage.getItem('dn.mobile.mini-player.v1.' + suffix);
            const small = value => value && value.length <= 4096 ? value : '';
            let awake = false;
            try { awake = JSON.parse(small(surface)).keepScreenOn === true; } catch (_) {}
            return [JSON.stringify([current === null, small(surface), small(start), small(mini), awake])];
        })()
    """.trimIndent()
}

// A separate preview and TV cannot read the 1.8 phone's private store.
internal val Context.canReadEarlierWebStorage: Boolean
    get() = EarlierSignIn.hasLegacyContainer(packageName)

internal suspend fun importPhoneInterface(context: Context, session: app.otohari.core.DroppedNeedle.Session,
                                          key: String?, prefs: app.otohari.playback.PlaybackPreferences) {
    if (!context.canReadEarlierWebStorage) return
    val owner = key?.let(session::earlierPlaybackOwner) ?: return
    if (!prefs.needsPhoneSettings(owner.key)) return
    try {
        // One local lookup before choosing the launch screen. Never block sign-in on a missing WebView.
        val raw = kotlinx.coroutines.withTimeoutOrNull(1500L) {
            readEarlierStorage(context, earlierInterfaceScript(owner.server, owner.user))
        } ?: return
        if (session.earlierPlaybackOwner(owner.key) !== owner) return
        val row = JSONArray(raw)
        prefs.restorePhoneSettings(owner.key, app.otohari.core.InterfaceAppearance.restore(row.getString(1), row.getBoolean(0)),
            app.otohari.core.StartScreen.restore(row.getString(2)), app.otohari.core.MiniLayout.restore(row.getString(3)), row.getBoolean(4))
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        // An unavailable local store is retried on next launch.
    }
}

internal suspend fun readEarlierHome(context: Context, owner: EarlierPlaybackOwner) =
    readEarlierStorage(context, earlierHomeScript(owner.server, owner.user))

internal fun earlierSectionsScript(server: String, user: String, library: Boolean): String {
    val scope = JSONArray().put(server.trimEnd('/')).put(user).jsLiteral()
    return """
        (() => {
            if (location.origin !== 'https://localhost') return null;
            const scope = $scope;
            const saved = localStorage.getItem('dn.mobile.boards.v2.' + JSON.stringify(scope));
            if (saved && saved.length > 2097152) return null;
            const boards = saved === null ? {} : JSON.parse(saved);
            const library = $library;
            const page = library ? 'library' : 'discover';
            const modern = !library && localStorage.getItem('otohari.discover.registry.' + scope[0]) === '3.2';
            const hidden = (boards.initialHidden && boards.initialHidden[page]) || [];
            if (!Array.isArray(hidden) || hidden.length > 192 || hidden.some(id => typeof id !== 'string')) return null;
            let sections = boards.layouts && boards.layouts[page];
            if (sections === undefined) {
                const legacy = localStorage.getItem('dn.mobile.layout.v1.' + JSON.stringify(scope.concat(page)));
                if (legacy !== null) {
                    if (legacy.length > 65536) return null;
                    sections = JSON.parse(legacy);
                } else {
                    if (library) return [];
                    // Match 1.8's starter layout only when inherited visibility changed it.
                    const defaults = modern
                        ? ['weekly_set', 'new_from_your_artists', 'gaps_in_your_artists', 'from_your_shelves',
                            'sound_bench', 'daily_mixes', 'radio_sections', 'genre_list']
                        : ['top_picks', 'because_you_listen_to', 'fresh_releases', 'genre_list'];
                    const ids = defaults.map(key => 'discover-' + key);
                    if (!ids.some(id => hidden.includes(id))) return [];
                    sections = ids.map(id => ({id, title: '', preview: true}));
                }
            }
            if (!Array.isArray(sections) || sections.length > 192) return null;
            // Read one board. Leave filter rules, links and unrelated settings in legacy storage.
            const rows = sections.map(({id, title, hidden, preview, display}) => {
                if (typeof id !== 'string') throw new Error('Invalid section');
                if (!id.startsWith(page + '-') || id.startsWith('library-filter-')) return {id};
                let style;
                if (display) {
                    const {layout, columns, listColumns, rows, density} = display;
                    style = {layout, columns, listColumns, rows, density};
                }
                return {id, title: typeof title === 'string' ? title : undefined, hidden, preview, display: style};
            });
            const shallow = (value, depth) => value === null || typeof value !== 'object'
                || (depth > 0 && Object.values(value).every(item => shallow(item, depth - 1)));
            if (!shallow(rows, 3)) return null;
            const payload = JSON.stringify({sections: rows, hidden, modern});
            return payload.length <= 65536 ? [payload] : null;
        })()
    """.trimIndent()
}

internal suspend fun readEarlierDiscover(context: Context, owner: EarlierPlaybackOwner) =
    readEarlierStorage(context, earlierSectionsScript(owner.server, owner.user, library = false))

internal suspend fun readEarlierPlaylistPins(context: Context, owner: EarlierPlaybackOwner): String? {
    // Distinguish a successful empty lookup from a timeout. Retry only failed reads next launch.
    val data = kotlinx.coroutines.withTimeoutOrNull(1500L) {
        readEarlierStorage(context, earlierPinScript(owner.server, owner.user, playlistsOnly = true)).orEmpty()
    } ?: throw java.io.IOException()
    return data.ifEmpty { null }
}

internal suspend fun readEarlierPins(context: Context, owner: EarlierPlaybackOwner) =
    readEarlierStorage(context, earlierPinScript(owner.server, owner.user))

internal suspend fun earlierLayouts(context: Context, owner: EarlierPlaybackOwner, wide: Boolean, offset: Int): String {
    val scope = JSONArray().put(owner.server.trimEnd('/')).put(owner.user).jsLiteral()
    check(context.canReadEarlierWebStorage)
    val reader = context.assets.open("legacy/earlier_player_layouts.js").bufferedReader().use { it.readText() }
    return checkNotNull(readEarlierStorage(context, """
        location.origin === 'https://localhost' ? [$reader($scope, {wide: $wide, offset: $offset})] : null
    """.trimIndent()))
}

internal suspend fun earlierSavedQueues(context: Context, owner: EarlierPlaybackOwner, id: String): String {
    val scope = JSONArray().put(owner.server.trimEnd('/')).put(owner.user)
    val args = JSONArray().put(scope).put(id).jsLiteral()
    check(context.canReadEarlierWebStorage)
    val reader = context.assets.open("legacy/earlier_saved_queues.js").bufferedReader().use { it.readText() }
    return checkNotNull(readEarlierStorage(context, """
        if (location.origin === 'https://localhost') {
            window.queueText = null;
            $reader(...$args).then(text => window.queueText = text, () => window.queueText = false);
        }
        void 0;
    """.trimIndent(), asyncQueue = true))
}

@SuppressLint("SetJavaScriptEnabled")
private suspend fun readEarlierStorage(context: Context, script: String, asyncQueue: Boolean = false): String? {
    check(context.canReadEarlierWebStorage)
    val view = WebView(context)
    try {
        val ready = CompletableDeferred<Unit>()
        suspend fun evaluate(source: String): String {
            val result = CompletableDeferred<String>()
            view.evaluateJavascript(source) { result.complete(it ?: "null") }
            return result.await()
        }
        view.settings.apply {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = true
            javaScriptEnabled = true
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
            override fun onPageFinished(view: WebView, url: String) { ready.complete(Unit) }
        }
        val rows = kotlinx.coroutines.withTimeoutOrNull(if (asyncQueue) 15000L else 5000L) {
            view.loadDataWithBaseURL(origin, document, "text/html", "UTF-8", origin)
            ready.await()
            val response = evaluate(script)
            if (!asyncQueue) JSONArray(response) else {
                // Avoid a large WebView IPC response. Keep JavaScript isolated from native methods.
                val text = StringBuilder()
                while (true) {
                    val start = text.length
                    val chunk = evaluate("window.queueText === null ? null : typeof window.queueText === 'string' ? [window.queueText.slice($start, $start + 65536)] : false")
                    if (chunk == "false") throw java.io.IOException("Earlier queue storage is unavailable")
                    if (chunk == "null") {
                        kotlinx.coroutines.delay(30)
                        continue
                    }
                    val part = JSONArray(chunk).get(0) as String
                    text.append(part)
                    require(text.length <= app.otohari.core.QueueSnapshot.MAX_BYTES)
                    if (part.length < 65536) break
                }
                JSONArray().put(text.toString())
            }
        } ?: throw java.io.IOException()
        return if (rows.length() == 0) null else rows.get(0) as String
    } finally {
        view.stopLoading()
        view.destroy()
    }
}

internal val importer: EarlierStorage? = EarlierStorage(
    description = "Android WebView is used only to import local data from OtoHari 1.8.",
    restoreSettings = ::importPhoneInterface,
    playlistPins = ::readEarlierPlaylistPins,
    pins = ::readEarlierPins,
    home = ::readEarlierHome,
    library = { context, owner ->
        readEarlierStorage(context, earlierSectionsScript(owner.server, owner.user, library = true))
    },
    discover = ::readEarlierDiscover,
    layouts = ::earlierLayouts,
    queues = ::earlierSavedQueues
)
