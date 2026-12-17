package app.otohari.listening

import app.otohari.core.SignOutPending
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceVaultTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun vault() = DeviceVault(RuntimeEnvironment.getApplication()) { key }
    private val file get() = File(RuntimeEnvironment.getApplication().noBackupFilesDir, "session.v1")

    @Test fun pendingOnlyVaultNeverRestoresOrEnablesAuto() = runBlocking {
        val client = "otohari"
        val server = JourneyServer().client(client)
        val account = server.link("phone") {}
        vault().pair(client, account, true)
        assertTrue(vault().hasPhoneSession())
        val before = file.readBytes()
        assertFalse(before.decodeToString().contains("music.example"))
        vault().signOut(client, account, true)
        assertFalse(file.readBytes().contentEquals(before))
        assertFalse(file.readBytes().decodeToString().contains("fixture"))
        assertFalse(vault().hasPhoneSession())
        assertNull(vault().load(client))
        assertThrows(SignOutPending::class.java) { vault().pair(client, account, false) }
        val item = vault().pending(client).single()
        vault().complete(client, item.id)
        assertFalse(file.exists())
    }

    @Test fun temporaryPhoneSignInCannotReactivateOlderLoginAfterRestart() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prior = context.getSharedPreferences("WSSecureStorageSharedPreferences", 0)
        prior.edit().putString(app.otohari.core.EarlierSignIn.KEY, "synthetic").apply()
        val login = EarlierPhoneLogin(context)
        assertTrue(login.available())
        vault().pair("otohari", JourneyServer().client("otohari").link("phone") {}, false)
        assertFalse(file.exists())
        assertFalse(EarlierPhoneLogin(context).available())
    }

    @Test fun temporarySignInNeverWritesAndModifiedCiphertextCannotRestore() = runBlocking {
        val client = "otohari-tv"
        val account = JourneyServer().client().link("TV") {}
        vault().pair(client, account, false)
        vault().signOut(client, account, false)
        assertFalse(file.exists())
        vault().pair(client, account, true)
        assertEquals(account.offlineScope, vault().load(client)?.offlineScope)
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows(Exception::class.java) { vault().load(client) }
        vault().clear()
        assertFalse(file.exists())
    }
}
