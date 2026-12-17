package app.otohari.core

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NearbyTVTest {
    private val qr = "OTOHARI-TV1:192.168.1.11:54321:000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    private val tv = checkNotNull(NearbyTV.parse(qr))
    private val server = "https://music.example/dn"
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun scopesAndDestinations() {
        assertEquals(qr, tv.qr)
        for (bad in listOf("192.168.1.011", "127.0.0.1", "169.254.1.1", "1.1.1.1", "172.32.0.1",
            "music.example", "10.1", "localhost", "::1", "192.168.1.256")) {
            assertNull(NearbyTV.parse(qr.replace(tv.host, bad)))
        }
        for (bad in listOf(qr + "x", qr + "\n", qr.dropLast(1), qr.replace("54321", "00080"),
            qr.replace("54321", "70000"), qr.replace("TV1", "TV2"))) assertNull(NearbyTV.parse(bad))
        val lan = checkNotNull(NearbyTV.Network.lan("192.168.1.99", 25))
        fun neighbor(host: String) = lan.neighbor(checkNotNull(NearbyTV.ipv4(host)))
        assertTrue(neighbor(tv.host))
        for (ip in listOf("192.168.1.0", "192.168.1.99", "192.168.1.127", "192.168.1.128", "10.0.0.1"))
            assertFalse(neighbor(ip))
    }

    @Test fun fixedFramesInteroperateAndRejectReplay() {
        val hello = bytes("000102030405060708090a0b084aa02a5bf9a932623590cb9b133636568c85f7")
        assertEquals("OHv1", tv.open("hello", hello).decodeToString())
        val code = bytes("18191a1b1c1d1e1f20212223525d0322e87da7bfd079e78f3386ec1e92b11859d2a1")
        val nonce = ByteArray(12) { (it + 12).toByte() }
        assertEquals("$server/connect/device#code=ABC-234", tv.approval(code, nonce, server))
        val clear = server.encodeToByteArray().copyOf(1024)
        val packet = tv.seal("server", clear, hello)
        assertEquals(server, tv.address(packet, hello))
        assertThrows(GeneralSecurityException::class.java) { tv.address(packet, tv.seal("hello", byteArrayOf())) }
        assertThrows(GeneralSecurityException::class.java) { tv.approval(code, packet, server) }
        assertThrows(GeneralSecurityException::class.java) { tv.open("code", hello) }
        assertThrows(GeneralSecurityException::class.java) { NearbyTV.parse(qr.dropLast(1) + "0")!!.open("hello", hello) }
        packet[99] = (packet[99].toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { tv.address(packet, hello) }
        for (bad in listOf("http://insecure", "$server?token=x", "$server/connect/device#code=ABC-234"))
            assertNull(tv.address(tv.seal("server", bad.encodeToByteArray().copyOf(1024), hello), hello))
    }

    @Test fun realLoopbackSendsOnlyAddressAndCode() = runBlocking {
        val loop = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loop).use { listener ->
            val receiver = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    val (address, frame) = checkNotNull(tv.readFrom(socket))
                    assertEquals(server, address)
                    tv.reply(socket, frame, "ABC-234")
                }
            }
            Socket(loop, listener.localPort).use { phone ->
                assertEquals("$server/connect/device#code=ABC-234", tv.sendOn(phone, server))
            }
            receiver.await()
        }
    }
}
