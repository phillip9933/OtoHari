package app.otohari.listening

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import app.otohari.core.DroppedNeedle
import app.otohari.core.SessionJournal
import java.util.UUID
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private fun deviceKey(create: Boolean): SecretKey {
    val alias = "otohari.device.v1"
    val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (keys.getKey(alias, null) as? SecretKey)?.let { return it }
    check(create)
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build())
    return generator.generateKey()
}


/** Only the ciphertext and its random IV leave Android Keystore's encryption boundary. */
internal class DeviceVault(private val context: Context, private val key: (Boolean) -> SecretKey = ::deviceKey) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "session.v1"))
    // Playback, Auto and the activity may have separate vault instances.
    private companion object { val lock = Any() }

    private fun write(data: ByteArray?) {
        if (data == null) {
            file.delete()
            check(!exists())
            return
        }
        require(data.size in 1..SessionJournal.MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val iv = cipher.iv
        check(iv.size == 12)
        val ciphertext = cipher.doFinal(data)
        val stream = file.startWrite()
        try {
            stream.write(iv)
            stream.write(ciphertext)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        // AtomicFile may only log a failed rename. Confirm the new ciphertext was committed.
        val committed = file.readFully()
        check(committed.size == iv.size + ciphertext.size && iv.indices.all { committed[it] == iv[it] } &&
            ciphertext.indices.all { committed[it + iv.size] == ciphertext[it] })
    }

    private fun exists() = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()

    private fun read(client: String): SessionJournal {
        val sealed = try { file.readFully() } catch (error: java.io.FileNotFoundException) {
            if (exists()) throw error
            return SessionJournal.read(null, client)
        }
        require(sealed.size in 29..(SessionJournal.MAX_BYTES + 28))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed, 0, 12))
        val bytes = cipher.doFinal(sealed, 12, sealed.size - 12)
        return try { SessionJournal.read(bytes, client) } finally { bytes.fill(0) }
    }

    fun hasStoredData() = synchronized(lock) { exists() }

    fun hasPhoneSession() = runCatching { load("otohari") != null }.getOrDefault(false)

    fun load(client: String) = synchronized(lock) { read(client).active }

    fun pair(client: String, account: DroppedNeedle.Session, remember: Boolean) = synchronized(lock) {
        val journal = read(client)
        val trimmed = journal.prune(System.currentTimeMillis())
        journal.pair(account, remember)
        // A temporary sign-in must not bring back a different 1.8 account on restart.
        if (!remember && client == "otohari") EarlierPhoneLogin(context).retire()
        if (remember || trimmed) journal.write(::write)
    }

    fun signOut(client: String, account: DroppedNeedle.Session, remembered: Boolean) = synchronized(lock) {
        if (remembered) {
            val journal = read(client)
            journal.signOut(account, System.currentTimeMillis())
            journal.write(::write)
        }
        EarlierPhoneLogin(context).retire()
    }

    fun pending(client: String) = synchronized(lock) {
        val journal = read(client)
        if (journal.prune(System.currentTimeMillis())) journal.write(::write)
        journal.pending
    }

    fun complete(client: String, id: UUID) = synchronized(lock) {
        // Re-read after network I/O to preserve a new login or other pending logout.
        val journal = read(client)
        if (journal.complete(id)) journal.write(::write)
    }

    fun clear() = synchronized(lock) {
        EarlierPhoneLogin(context).retire()
        write(null)
    }
}
