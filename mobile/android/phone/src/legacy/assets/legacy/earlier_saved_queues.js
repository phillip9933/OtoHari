// Read only the signed-in listener's 1.8 summaries, or one selected queue.
// The caller creates an empty local page. No requests, markup, URLs or native bridge.
(async function earlierSavedQueues(scope, selected) {
    const check = ok => { if (!ok) throw new Error("Cannot read earlier queue"); };
    const uuid = id => typeof id === "string" && /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id);
    const owner = key => Array.isArray(key) && key.length === 3 && key[0] === scope[0] && key[1] === scope[1];
    const validID = id => typeof id === "string" && /^[a-z0-9_-]{1,128}$/i.test(id);
    const header = (value, key) => {
        const {id, name, count} = value;
        check(owner(key) && uuid(id) && id === key[2] && typeof name === "string" && name.trim() === name &&
            name.length && name.length <= 100 && !/[\x00-\x1f\x7f-\x9f]/.test(name) &&
            Number.isInteger(count) && count >= 1 && count <= 10000);
        return {id, name, count};
    };
    check(Array.isArray(scope) && scope.length === 2 && scope.every(x => typeof x === "string" && x.length));
    check(selected === "" || uuid(selected));
    const db = await new Promise((resolve, reject) => {
        const request = indexedDB.open("otohari.device-queues");
        request.onupgradeneeded = () => {
            // No database on a new installation. Abort even the implicit creation.
            request.transaction.abort();
            resolve(null);
        };
        request.onerror = request.onblocked = () => reject(new Error("Storage unavailable"));
        request.onsuccess = () => resolve(request.result);
    });
    if (!db) { check(!selected); return "[]"; }
    try {
        check(db.version === 1);
        const tx = db.transaction(["names", "contents"], "readonly");
        const names = tx.objectStore("names");
        if (!selected) {
            const range = IDBKeyRange.bound(scope, scope.concat([[]]));
            const list = await new Promise((resolve, reject) => {
                const request = names.openCursor(range);
                const rows = [];
                request.onerror = () => reject(request.error);
                request.onsuccess = () => {
                    const cursor = request.result;
                    if (!cursor) return resolve(rows);
                    if (rows.length >= 10000) return reject(new Error("Too many queues"));
                    try { rows.push(header(cursor.value, cursor.key)); }
                    catch (_) { /* A broken summary must not hide other queues. */ }
                    cursor.continue();
                };
            });
            return JSON.stringify(list);
        }
        const key = scope.concat(selected);
        const get = store => new Promise((resolve, reject) => {
            const request = store.get(key);
            request.onsuccess = () => resolve(request.result);
            request.onerror = () => reject(request.error);
        });
        const [summary, contents] = await Promise.all([get(names), get(tx.objectStore("contents"))]);
        const item = header(summary, key);
        const {snapshot, tracks} = contents;
        const {track_ids: ids, cursor, position_ms: position, repeat, shuffle_order: order, up_next: priority = []} = snapshot;
        const index = i => Number.isInteger(i) && i >= 0 && i < item.count;
        check(Array.isArray(ids) && ids.length === item.count && Array.from(ids).every(validID) && index(cursor));
        check(Number.isInteger(position) && position >= 0 && position <= 604800000 && ["off","one","all"].includes(repeat));
        check(order === null || (Array.isArray(order) && order.length === ids.length && Array.from(order).every(index)
            && new Set(order).size === ids.length));
        check(Array.isArray(priority) && priority.length <= ids.length && Array.from(priority).every(index));
        check(Array.isArray(tracks) && tracks.length > 0 && tracks.length <= ids.length);
        const fields = ["title","artist","album","duration","artistId","albumId","genre","format","releaseGroupMbid",
            "artistMbid","recordingMbid","albumArtist","albumArtistId","trackNumber","discNumber","replayGainTrackDb",
            "replayGainAlbumDb","replayGainTrackPeak","replayGainAlbumPeak","year"];
        let budget = 8 * 1024 * 1024;
        const songs = tracks.map(track => {
            check(validID(track.id) && typeof track.title === "string");
            const song = {id: track.id};
            for (const field of fields) {
                const value = track[field];
                if (typeof value === "string") {
                    budget -= value.length;
                    check(budget >= 0 && value.length <= 65536);
                    song[field] = value;
                } else if (Number.isFinite(value)) song[field] = value;
            }
            return song;
        });
        const payload = JSON.stringify({item, ids, cursor, position, repeat, order, priority, songs});
        check(payload.length <= 8 * 1024 * 1024);
        return payload;
    } finally { db.close(); }
})
