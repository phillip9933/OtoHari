((scope, selection) => {
    // Both storage formats use the listener, full server path and original board.
    const { wide, offset } = selection;
    const suffix = JSON.stringify([...scope, wide ? 'player-wide' : 'player']);
    const active = 'dn.mobile.layout.v1.' + suffix;
    const prefix = 'otohari.player.presets.v1.' + suffix + '.';
    const keys = Object.keys(localStorage).filter(key => key.startsWith(prefix)).sort();
    if (Object.prototype.hasOwnProperty.call(localStorage, active)) keys.unshift(active);

    // Bound both the native JSON depth and the WebView reply. Never repair a
    // malformed layout by dropping unsupported controls or changing its grid.
    const shallow = (value, depth) => value === null || typeof value !== 'object' ||
        (depth > 0 && Object.values(value).every(child => shallow(child, depth - 1)));
    const entries = keys.slice(offset, offset + 4).map(key => {
        const text = localStorage.getItem(key);
        if (!text || text.length > 65536 || key.length > prefix.length + 80) return null;
        try {
            const layout = JSON.parse(text);
            if (!layout || !Array.isArray(layout.sections) || !shallow(layout, 4)) return null;
            if (key === active) {
                if (layout.version !== 3 || layout.itemStyles !== true || Object.keys(layout).length !== 3) return null;
                delete layout.itemStyles;
                layout.format = 'droppedneedle-player-layout';
            } else if (layout.version !== 2 && layout.version !== 3) return null;
            const json = JSON.stringify(layout);
            return new TextEncoder().encode(json).length <= 65536
                ? { name: key === active ? null : key.slice(prefix.length), layout: json } : null;
        } catch (_) { return null; }
    });
    return JSON.stringify({ entries, more: offset + entries.length < keys.length });
})
