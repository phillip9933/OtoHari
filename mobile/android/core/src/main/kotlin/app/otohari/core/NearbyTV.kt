package app.otohari.core

import java.io.Closeable
import java.io.EOFException
import java.net.SocketTimeoutException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*

/** One short-lived, single-use transfer. The TV's DN polling secret never enters this API. */
class NearbyTV private constructor(val host: String, internal val port: Int, private val key: ByteArray) {
    private val prefix = "OTOHARI-TV1:$host:$port:"
    internal val qr get() = prefix + key.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    companion object {
        private val random = SecureRandom()
        private val pattern = Regex("OTOHARI-TV1:([0-9.]{7,15}):([1-9][0-9]{4}):([0-9a-f]{64})")
        private val code = Regex("[A-Z2-9]{6}")
        private const val overhead = 12 + 16
        internal fun ipv4(host: String): Inet4Address? {
            val nums = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && n.toString() == it } ?: return null }
            if (nums.size != 4) return null
            return InetAddress.getByAddress(ByteArray(4) { nums[it].toByte() }) as Inet4Address
        }

        fun parse(text: String): NearbyTV? {
            val (host, port, hex) = pattern.matchEntire(text)?.destructured ?: return null
            if (ipv4(host)?.isSiteLocalAddress != true || port.toInt() !in 10240..65535) return null
            return NearbyTV(host, port.toInt(), ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
        }
    }

    // Fixed-size AES-256-GCM frames. Each role authenticates the preceding random nonce.
    internal fun seal(role: String, clear: ByteArray, previous: ByteArray = byteArrayOf()): ByteArray {
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD((prefix + role).encodeToByteArray() + previous.take(12).toByteArray())
        return nonce + cipher.doFinal(clear)
    }

    internal fun open(role: String, frame: ByteArray, previous: ByteArray = byteArrayOf()): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, frame, 0, 12))
        cipher.updateAAD((prefix + role).encodeToByteArray() + previous.take(12).toByteArray())
        return cipher.doFinal(frame, 12, frame.size - 12)
    }

    internal fun address(frame: ByteArray, hello: ByteArray): String? {
        val text = open("server", frame, hello).decodeToString().trimEnd('\u0000')
        return ServerQr.address(text)
    }

    internal fun approval(frame: ByteArray, sent: ByteArray, server: String): String {
        val value = open("code", frame, sent).decodeToString()
        require(code.matches(value))
        return "$server/connect/device#code=" + value.chunked(3).joinToString("-")
    }

    class Network private constructor(private val local: Inet4Address, private val bits: Int) {
        companion object {
            fun lan(host: String, prefixLength: Int): Network? {
                val ip = ipv4(host) ?: return null
                if (!ip.isSiteLocalAddress || prefixLength !in 8..30) return null
                return Network(ip, prefixLength)
            }
        }

        internal fun neighbor(address: InetAddress): Boolean {
            if (address !is Inet4Address || address == local || !address.isSiteLocalAddress) return false
            fun number(ip: InetAddress) = ip.address.fold(0) { n, b -> (n shl 8) or (b.toInt() and 255) }
            val mask = -1 shl (32 - bits)
            val target = number(address)
            return (target and mask) == (number(local) and mask) &&
                (target and mask.inv()) != 0 && (target or mask) != -1
        }

        /** Connect only to the directly attached LAN. No proxy, DNS, discovery or port supplied by a URL. */
        suspend fun send(tv: NearbyTV, server: String): String = withContext(Dispatchers.IO) {
            require(ServerQr.address(server) == server)
            val ip = requireNotNull(ipv4(tv.host))
            require(neighbor(ip))
            timed(Socket(Proxy.NO_PROXY), 95_000) { socket ->
                socket.bind(InetSocketAddress(local, 0))
                socket.connect(InetSocketAddress(ip, tv.port), 5000)
                tv.sendOn(socket, server)
            }
        }

        suspend fun receive(show: suspend (String) -> Unit, review: suspend (String) -> String) =
            withContext(Dispatchers.IO) {
                timed(ServerSocket(), 120_000) { listener ->
                    listener.bind(InetSocketAddress(local, 0), 2)
                    require(listener.localPort in 10240..65535)
                    val tv = NearbyTV(requireNotNull(local.hostAddress), listener.localPort, ByteArray(32).also(random::nextBytes))
                    show(tv.qr)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        listener.accept().use { socket ->
                            if (!neighbor(socket.inetAddress)) return@use
                            val request = try { tv.readFrom(socket) }
                            catch (_: IOException) { null }
                            catch (_: GeneralSecurityException) { null }
                            if (request != null) {
                                currentCoroutineContext().ensureActive()
                                listener.close()
                                val value = review(request.first)
                                currentCoroutineContext().ensureActive()
                                tv.reply(socket, request.second, value)
                                return@timed
                            }
                        }
                    }
                }
            }
    }

    internal fun readFrom(socket: Socket): Pair<String, ByteArray>? {
        socket.soTimeout = 4000
        val hello = seal("hello", "OHv1".encodeToByteArray())
        socket.getOutputStream().write(hello)
        val frame = socket.readFrame(1024)
        return (address(frame, hello) ?: return null) to frame
    }

    internal fun reply(socket: Socket, sent: ByteArray, value: String) {
        val short = value.replace("-", "")
        require(code.matches(short))
        socket.getOutputStream().write(seal("code", short.encodeToByteArray(), sent))
    }

    internal fun sendOn(socket: Socket, server: String): String {
        socket.soTimeout = 5000
        val hello = socket.readFrame(4)
        require(open("hello", hello).decodeToString() == "OHv1")
        require(ServerQr.address(server) == server)
        val sent = seal("server", server.encodeToByteArray().copyOf(1024), hello)
        socket.getOutputStream().write(sent)
        socket.soTimeout = 85000
        return approval(socket.readFrame(6), sent, server)
    }

    // A peer sending just one byte at a time cannot reset the deadline.
    private fun Socket.readFrame(length: Int): ByteArray {
        val data = ByteArray(length + overhead)
        val deadline = System.nanoTime() + soTimeout * 1_000_000L
        var position = 0
        val stream = getInputStream()
        while (position < data.size) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw SocketTimeoutException()
            soTimeout = (remaining / 1_000_000L).toInt().coerceAtLeast(1)
            val n = stream.read(data, position, data.size - position)
            if (n < 0) throw EOFException()
            position += n
        }
        return data
    }
}

private suspend fun <T : Closeable, R> timed(resource: T, ms: Long, action: suspend (T) -> R): R =
    resource.use {
        withTimeoutOrNull(ms) {
            // Cancellation must wake a blocked accept/read even on older Android versions.
            val closer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { runCatching { resource.close() } }
            }
            try { action(resource) } finally { closer.cancel() }
        } ?: throw IOException("Setup expired")
    }
