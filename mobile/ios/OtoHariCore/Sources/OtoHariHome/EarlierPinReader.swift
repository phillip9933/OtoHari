#if os(iOS)
import WebKit
import OtoHariMigration
import OtoHariCore

/// Only the local Capacitor origin in this app container can supply earlier settings.
@MainActor
private final class LocalHomePage: NSObject, WKURLSchemeHandler {
    static let origin = URL(string: "capacitor://localhost/")!

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard task.request.url == Self.origin else {
            task.didFailWithError(DNError.invalidResponse)
            return
        }
        let page = Data(#"<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src 'none'">"#.utf8)
        task.didReceive(URLResponse(url: Self.origin, mimeType: "text/html", expectedContentLength: page.count,
                                   textEncodingName: "utf-8"))
        task.didReceive(page)
        task.didFinish()
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}
}

@MainActor
public final class EarlierPhoneStorage: NSObject, WKNavigationDelegate {
    private var scope = [String]()
    private var prefixes = [String]()
    private var homeLayout = false
    private var scriptSelection: (resource: String, value: Any)?

    public static func layouts(_ identity: Data, target: LayoutTarget, offset: Int) async throws -> EarlierLayouts {
        let reader = EarlierPhoneStorage()
        reader.scriptSelection = ("earlier_player_layouts", ["wide": target.wide, "offset": offset] as [String: Any])
        guard let text = try await reader.read(identity, keys: []).first else { throw DNError.invalidResponse }
        return try EarlierLayouts(text, target: target, offset: offset)
    }

    public static func savedQueues(_ identity: Data, id: String) async throws -> String {
        let reader = EarlierPhoneStorage()
        reader.scriptSelection = ("earlier_saved_queues", id)
        guard let text = try await reader.read(identity, keys: []).first else { throw DNError.invalidResponse }
        return text
    }
    private var result: Result<[String], Error>?

    static func home(_ identity: Data) async throws -> String? {
        let reader = EarlierPhoneStorage()
        reader.homeLayout = true
        return try await reader.read(identity, keys: []).first
    }

    static func library(_ identity: Data) async throws -> String? {
        try await EarlierPhoneStorage().read(identity, keys: ["library"]).first
    }

    static func discover(_ identity: Data) async throws -> String? {
        let rows = try await EarlierPhoneStorage().read(identity, keys: [])
        return rows.first
    }

    static func playlistPins(_ identity: Data) async throws -> String? {
        try await EarlierPhoneStorage().read(identity, keys: ["dn.mobile.home-pins.v1.", "playlists"]).first
    }

    static func pins(_ identity: Data) async throws -> String? {
        let rows = try await EarlierPhoneStorage().read(identity, keys: ["dn.mobile.home-pins.v1."])
        return rows.first
    }

    public static func phoneSettings(_ identity: Data) async throws -> EarlierPhoneSettings {
        let rows = try await EarlierPhoneStorage().read(identity, keys: ["dn.mobile.interface.v2"])
        guard rows.count == 3 else { throw DNError.invalidResponse }
        return EarlierPhoneSettings(style: String(rows[0].dropFirst()), legacy: rows[0].first == "1",
                                    start: rows[1], mini: rows[2])
    }

    public static func streaming(_ identity: Data) async throws -> EarlierStreaming {
        let rows = try await EarlierPhoneStorage().read(identity, keys: ["dn.mobile.stream.v1.", "dn.mobile.stream.v2."])
        guard rows.count == 2 else { throw DNError.invalidResponse }
        return EarlierStreaming(legacy: rows[0], profiles: rows[1])
    }

    private func read(_ identity: Data, keys: [String]) async throws -> [String] {
        guard EarlierSignIn.canReadEarlierWebStorage else { throw DNError.invalidResponse }
        prefixes = keys
        scope = try JSONDecoder().decode([String].self, from: identity)
        guard scope.count == 2, !scope.contains(where: { $0.isEmpty }) else { throw DNError.invalidResponse }
        while scope[0].hasSuffix("/") { scope[0].removeLast() }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .default()
        configuration.setURLSchemeHandler(LocalHomePage(), forURLScheme: "capacitor")
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = self
        defer {
            view.navigationDelegate = nil
            view.stopLoading()
        }
        view.load(URLRequest(url: LocalHomePage.origin))
        let attempts = (keys == ["dn.mobile.interface.v2"] || keys.last == "playlists") ? 30 : 100
        for _ in 0..<attempts {
            try Task.checkCancellation()
            if let result { return try result.get() }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        throw URLError(.timedOut)
    }

    public func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                        decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void) {
        guard action.targetFrame?.isMainFrame == true, action.request.url == LocalHomePage.origin else {
            result = .failure(DNError.invalidResponse)
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    public func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        result = .failure(error)
    }

    public func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        result = .failure(error)
    }

    public func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView.url == LocalHomePage.origin else { result = .failure(DNError.invalidResponse); return }
        if let selected = scriptSelection {
            guard let script = MigrationScripts.read(selected.resource) else {
                result = .failure(DNError.invalidResponse)
                return
            }
            webView.callAsyncJavaScript("return await \(script)(scope, selected)",
                arguments: ["scope": scope, "selected": selected.value], in: nil, in: .defaultClient) { [weak self] response in
                guard case .success(let value) = response, let text = value as? String else {
                    self?.result = .failure(DNError.invalidResponse)
                    return
                }
                self?.result = .success([text])
            }
            return
        }
        webView.callAsyncJavaScript("""
            if (prefixes.length === 1 && prefixes[0] === 'dn.mobile.interface.v2') {
                const current = localStorage.getItem('dn.mobile.interface.v2');
                const value = current ?? localStorage.getItem('dn.mobile.interface.v1');
                const suffix = JSON.stringify(scope);
                const start = localStorage.getItem('dn.mobile.start-screen.v1.' + suffix);
                const mini = localStorage.getItem('dn.mobile.mini-player.v1.' + suffix);
                const small = item => item && item.length <= 4096 ? item : '';
                return [(current === null ? '1' : '2') + small(value), small(start), small(mini)];
            }
            if (homeLayout) {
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
            }
            if (prefixes.length === 0 || prefixes[0] === 'library') {
                const saved = localStorage.getItem('dn.mobile.boards.v2.' + JSON.stringify(scope));
                if (saved && saved.length > 2097152) return null;
                const boards = saved === null ? {} : JSON.parse(saved);
                const library = prefixes[0] === 'library';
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
            }
            const suffix = JSON.stringify(scope);
            if (prefixes[0] === 'dn.mobile.home-pins.v1.') {
                const playlistsOnly = prefixes[1] === 'playlists';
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
            }
            const rows = prefixes.map(key => localStorage.getItem(key + suffix) ?? '');
            if (rows.some(value => value.length > 2097152)) return null;
            return rows.every(value => !value) && rows.length === 1 ? [] : rows;
            """, arguments: ["scope": scope, "prefixes": prefixes, "homeLayout": homeLayout], in: nil, in: .defaultClient) { [weak self] response in
                guard case .success(let value) = response, let rows = value as? [String] else {
                    self?.result = .failure(DNError.invalidResponse)
                    return
                }
                self?.result = .success(rows)
            }
    }
}
#endif
