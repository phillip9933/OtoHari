package app.otohari.listening

import android.content.Context
import android.os.Process
import android.os.UserManager
import android.util.Base64
import app.otohari.core.EarlierSignIn
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Read the two SecureStorage entries owned by this install. Never create a
 * missing key, enumerate entries, or change the shipping sign-out journal. */
internal class EarlierPhoneLogin(private val context: Context) {
    private val retired = File(context.noBackupFilesDir, "earlier-sign-in-retired")
    private val prefs by lazy { context.getSharedPreferences("WSSecureStorageSharedPreferences", Context.MODE_PRIVATE) }

    fun available(): Boolean {
        val user = context.getSystemService(UserManager::class.java) ?: return false
        return user.isUserUnlocked && !user.isQuietModeEnabled(Process.myUserHandle()) &&
            !retired.exists() && !DeviceVault(context).hasStoredData() && prefs.contains(EarlierSignIn.KEY)
    }

    fun offlineOnly(login: EarlierSignIn): Boolean =
        context.getSharedPreferences("dn.offline." + login.offlineKey, Context.MODE_PRIVATE)
            .getBoolean("offlineOnly", false)

    fun retire() {
        // A local logout must also stick if the remote revocation fails.
        if (prefs.contains(EarlierSignIn.KEY) && !retired.exists()) check(retired.createNewFile() || retired.exists())
    }

    fun read(alias: String): String? {
        require(alias == EarlierSignIn.KEY || alias.startsWith("capacitor-storage_dn.mobile.cloudflare.https://"))
        check(available())
        val value = prefs.getString(alias, null) ?: return null
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = checkNotNull(keys.getKey(alias, null) as? SecretKey)
        return open(value, key) { Base64.decode(it, Base64.NO_PADDING or Base64.NO_WRAP) }
    }

    companion object {
        internal fun open(value: String, key: SecretKey, decode: (String) -> ByteArray): String {
            require(value.length in 1..88000)
            val parts = value.split('\u0010', limit = 3)
            require(parts.size == 2 && parts[1].length == 16)
            val iv = decode(parts[1])
            val ciphertext = decode(parts[0])
            require(iv.size == 12 && ciphertext.size in 17..65552)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val bytes = cipher.doFinal(ciphertext)
            return try { bytes.decodeToString(throwOnInvalidSequence = true) } finally { bytes.fill(0) }
        }
    }
}
