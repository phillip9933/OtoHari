package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountProfileTest {
    private val calls = mutableListOf<Request>()
    private val base = "https://example.test/music"
    private fun row(name: String = "Sam", login: String = "Sam_1", email: String? = null,
                    avatar: String? = null, id: String = "self") =
        200 to JSONObject().put("id", id).put("display_name", name).put("username_display", login)
            .put("username", login.lowercase()).put("email", email ?: JSONObject.NULL)
            .put("avatar_url", avatar ?: JSONObject.NULL).toString()
    private fun session(vararg queue: Pair<Int, String>): DroppedNeedle.Session {
        calls.clear()
        return DroppedNeedle(base, "otohari", { request, _ ->
            val (status, value) = queue[calls.size]
            calls += request
            Reply(status, value.toByteArray())
        }, { 0L }, {}).Session("fixture", "phone")
    }
    private fun body(index: Int) = JSONObject(Buffer().also { calls[index].body!!.writeTo(it) }.readUtf8())

    @Test fun sharingAnUnchangedDisplayNameRequiresExplicitConsentAndDirectoryVerification() = runBlocking {
        val hidden = 200 to """{"users":[{"id":"other","display_name":"Sam"}]}"""
        val visible = 200 to """{"users":[{"id":"self","display_name":"Sam"}]}"""
        val dn = session(row(), hidden, row(), row(), visible)
        val before = dn.accountProfile()
        assertFalse(dn.isDisplayNameListed(before))
        assertTrue(runCatching { dn.updateProfile(before, ProfileField.Name, "Sam") }.isFailure)
        assertTrue(runCatching { dn.updateProfile(before, ProfileField.Email, "", shareCurrentName = true) }.isFailure)
        assertEquals(2, calls.size)
        dn.updateProfile(before, ProfileField.Name, "Sam", shareCurrentName = true)
        assertEquals(listOf("GET", "GET", "GET", "PATCH", "GET"), calls.map { it.method })
        assertEquals(1, body(3).length())
        assertEquals("Sam", body(3).getString("display_name"))
        assertEquals("$base/api/v3/users/directory", calls.last().url.toString())
        val ignored = session(row(), row(), row(), hidden)
        val prior = ignored.accountProfile()
        assertTrue(runCatching { ignored.updateProfile(prior, ProfileField.Name, "Sam", shareCurrentName = true) }
            .exceptionOrNull() is ProfileProblem)
    }

    @Test fun editsOnlyTheSelectedFieldAndRetainsWebUpdates() = runBlocking {
        val other = row(email = "from@web.dev")
        val dn = session(row(), other, row("DJ", email = "from@web.dev"))
        val current = dn.accountProfile()
        val saved = dn.updateProfile(current, ProfileField.Name, " DJ ")
        assertEquals("from@web.dev", saved.value(ProfileField.Email))
        assertEquals("Sam_1", saved.value(ProfileField.Username))
        assertEquals(listOf("GET", "GET", "PATCH"), calls.map { it.method })
        assertTrue(calls.all { it.url.toString() == "$base/api/v3/me" && it.header("Authorization") == "Bearer fixture" })
        assertEquals(1, body(2).length())
        assertEquals("DJ", body(2).getString("display_name"))
        assertEquals("$base/profile#account", dn.accountPage)
    }

    @Test fun handlesUsernameCaseAndEmailRemoval() = runBlocking {
        val user = row(login = "SAM_1")
        val set = row(login = "SAM_1", email = "a@dn.test")
        val dn = session(row(), row(), user, user, set, set, user)
        val renamed = dn.updateProfile(dn.accountProfile(), ProfileField.Username, "SAM_1")
        val added = dn.updateProfile(renamed, ProfileField.Email, " A@DN.Test ")
        dn.updateProfile(added, ProfileField.Email, " ")
        assertEquals("$base/api/v3/me/username", calls[2].url.toString())
        assertEquals("SAM_1", body(2).getString("username"))
        assertEquals("$base/api/v3/me/email", calls[4].url.toString())
        assertEquals("a@dn.test", body(4).getString("email"))
        assertEquals("PUT", calls[6].method)
        assertEquals(JSONObject.NULL, body(6).get("email"))
    }

    @Test fun rejectsStaleCrossSessionMissingAndInvalidFields() = runBlocking {
        val snapshot = session(row()).accountProfile()
        val dn = session(row(), row("Web edit"))
        assertTrue(runCatching { dn.updateProfile(snapshot, ProfileField.Name, "New") }.isFailure)
        assertTrue(calls.isEmpty())
        val current = dn.accountProfile()
        assertTrue(runCatching { dn.updateProfile(current, ProfileField.Name, "New") }.exceptionOrNull() is ProfileProblem)
        assertTrue(calls.all { it.method == "GET" })
        val old = session(200 to """{"id":"me","display_name":"Sam"}""")
        val partial = old.accountProfile()
        assertFalse(partial.photoSupported)
        assertNull(partial.value(ProfileField.Email))
        assertTrue(runCatching { old.updateProfile(partial, ProfileField.Email, "a@b.dev") }.isFailure)
        assertEquals(1, calls.size)
        assertNull(ProfileField.Name.normalized("🎶".repeat(65)))
        assertNotNull(ProfileField.Name.normalized("🎶".repeat(64)))
        assertNull(ProfileField.Username.normalized("name with space"))
        assertNull(ProfileField.Email.normalized("x"))
    }

    @Test fun neverRetriesConflictsOrUnexpectedReceipts() = runBlocking {
        for (reply in listOf(409 to "{}", 500 to "{}", row("New", id = "other"), row())) {
            val dn = session(row(), row(), reply)
            assertTrue(runCatching { dn.updateProfile(dn.accountProfile(), ProfileField.Name, "New") }.isFailure)
            assertEquals(3, calls.size)
        }
    }

    @Test fun scopesPhotoToDNAndVerifiesUploadedBytes() = runBlocking {
        val external = row(avatar = "https://other.example/picture")
        val saved = row(avatar = "/api/v3/users/self/avatar?v=42-abc")
        val dn = session(external, 200 to "old", external, saved, 200 to "new")
        val current = dn.accountProfile()
        assertArrayEquals("old".toByteArray(), dn.profilePhoto(current))
        dn.setProfilePhoto(current, "new".toByteArray())
        assertEquals("$base/api/v3/users/self/avatar", calls[1].url.toString())
        assertEquals("$base/api/v3/me/avatar", calls[3].url.toString())
        assertEquals("POST", calls[3].method)
        assertEquals("bmV3", body(3).getString("image_base64"))
        assertEquals("$base/api/v3/users/self/avatar?v=42-abc", calls.last().url.toString())
        val mismatch = session(row(), row(), saved, 200 to "different")
        assertTrue(runCatching { mismatch.setProfilePhoto(mismatch.accountProfile(), "new".toByteArray()) }.isFailure)
        assertEquals(4, calls.size)
    }
}
