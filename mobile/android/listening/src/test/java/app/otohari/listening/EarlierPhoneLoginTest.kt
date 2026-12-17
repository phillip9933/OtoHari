package app.otohari.listening

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class EarlierPhoneLoginTest {
    @Test fun readsShippingStorageAndRejectsWrongKeyOrCorruption() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encode = Base64.getEncoder().withoutPadding()
        val data = "Synthetic login · 音"
        val value = encode.encodeToString(cipher.doFinal(data.toByteArray())) + '\u0010' + encode.encodeToString(cipher.iv)
        val decode = Base64.getDecoder()
        assertEquals(data, EarlierPhoneLogin.open(value, key, decode::decode))
        for (bad in listOf(value.drop(1), value + '\u0010', value.dropLast(1), "", value.replace('\u0010', ':'))) {
            assertTrue(runCatching { EarlierPhoneLogin.open(bad, key, decode::decode) }.isFailure)
        }
        assertTrue(runCatching { EarlierPhoneLogin.open(value, SecretKeySpec(ByteArray(32), "AES"), decode::decode) }.isFailure)
    }
}
