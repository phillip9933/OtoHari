package app.otohari.core

import org.json.JSONObject
import org.junit.Test

class WearLibraryTest {
    @Test fun ticketIsBoundedSingleUseAndScopedToSession() {
        var now = 1000L
        val phone = WearLibrary { now }
        val owner = Any()
        val album = Pin(Kind.Album, "private-id", "Rain")
        val playlist = Pin(Kind.Playlist, "private-id", "Sunday")
        val smart = Pin(Kind.Smart, "private-id", "Previously played")
        val blocked = listOf(Pin(Kind.Track, "unsupported", "Skip me"), Pin(Kind.Album, "url", "https://host.invalid/"))
        fun snapshot() = phone.snapshot(owner, blocked + listOf(album, album, playlist), listOf(smart) +
            (1..30).map { Pin(Kind.Album, "private-$it", "Album $it") })
        fun select(raw: String, index: Any) = JSONObject().put("ticket", JSONObject(raw).getString("ticket"))
            .put("index", index).toString()
        val list = snapshot()
        check(!list.contains("private") && !list.contains("https") && !list.contains("Skip me"))
        check(JSONObject(list).getJSONArray("items").length() == 12)
        val badTicket = JSONObject(list).getString("ticket")
        check(phone.resolve(owner, """{"ticket":"$badTicket","index":2,"index":1}""") == null)
        check(phone.resolve(owner, """{"ticket":"$badTicket","index":2,"extra":true}""") == null)
        for (bad in listOf(-1,12,1.0 + .2,"0",true)) check(phone.resolve(owner, select(list,bad)) == null)
        check(phone.resolve(owner, select(list,2).replace(badTicket, badTicket.uppercase())) === smart)
        check(phone.resolve(owner, select(list,2)) == null)
        val old = snapshot()
        val fresh = snapshot()
        check(phone.resolve(owner, select(old,0)) == null)
        check(phone.resolve(owner, select(fresh,1)) === playlist)
        check(phone.resolve(Any(), select(snapshot(),0)) == null)
        val expiring = snapshot()
        now += 120_000L
        check(phone.resolve(owner, select(expiring,0)) == null)
        val beforeLogout = snapshot()
        phone.clear()
        check(phone.resolve(owner, select(beforeLogout,0)) == null)
        check(phone.resolve(owner, select(snapshot(),0)) === album)
        check(JSONObject(phone.snapshot(owner, emptyList(), emptyList())).getJSONArray("items").length() == 0)
        val emoji = phone.snapshot(owner, listOf(Pin(Kind.Album, "id", "🎵".repeat(50))), emptyList())
        check(JSONObject(emoji).getJSONArray("items").getJSONObject(0).getString("title") == "🎵".repeat(20))
    }

    @Test fun watchRejectsMalformedRowsInsteadOfChangingIndices() {
        val library = WearLibrary { 100L }
        val second = Pin(Kind.Album, "id2", "Another")
        val raw = library.snapshot(this, listOf(Pin(Kind.Playlist, "id", "First"), second), emptyList())
        val selection = requireNotNull(WearLibrary.decode(raw))
        check(selection.rows.last() == WearLibrary.Row("Another", Kind.Album))
        check(selection.command(2) == null)
        check(WearLibrary.decode(raw.replace("First", "https://invalid")) == null)
        check(WearLibrary.decode(raw.replace("playlist", "track")) == null)
        check(WearLibrary.decode(raw.replace("First", "界".repeat(30))) == null)
        check(WearLibrary.decode(raw.replace("ticket", "token")) == null)
        check(library.resolve(this, selection.command(1)!!) === second)
    }
}
