package app.otohari.listening

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import app.otohari.core.DroppedNeedle
import app.otohari.core.ServerRouteConfig
import app.otohari.core.ServerRouteNetwork
import app.otohari.core.SessionJournal
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.security.KeyStore
import java.util.UUID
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

internal fun currentRouteNetwork(context: Context): ServerRouteNetwork {
    val manager = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        ?: return ServerRouteNetwork(ServerRouteNetwork.Transport.Unknown)
    val network = runCatching { manager.activeNetwork }.getOrNull()
        ?: return ServerRouteNetwork(ServerRouteNetwork.Transport.Offline)
    val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
        ?: return ServerRouteNetwork(ServerRouteNetwork.Transport.Unknown)
    val transport = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ServerRouteNetwork.Transport.Cellular
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ServerRouteNetwork.Transport.Wifi
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ServerRouteNetwork.Transport.Ethernet
        else -> ServerRouteNetwork.Transport.Other
    }
    val ssid = if (transport == ServerRouteNetwork.Transport.Wifi && Build.VERSION.SDK_INT >= 29) {
        runCatching {
            (caps.transportInfo as? WifiInfo)?.ssid?.trim('"')?.takeIf {
                it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true)
            }
        }.getOrNull()
    } else null
    return ServerRouteNetwork(transport, ssid)
}

private object RouteNetworkMonitor {
    private val lock = Any()
    private val sessions = mutableListOf<WeakReference<DroppedNeedle.Session>>()
    private var registered = false

    fun attach(appContext: Context, session: DroppedNeedle.Session) {
        session.updateRouteNetwork(currentRouteNetwork(appContext))
        val shouldRegister = synchronized(lock) {
            sessions.removeAll { it.get() == null }
            if (sessions.none { it.get() === session }) {
                sessions.add(WeakReference(session))
            }
            if (registered) false else {
                registered = true
                true
            }
        }
        if (!shouldRegister) return
        val manager = runCatching { appContext.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (manager == null) {
            synchronized(lock) { registered = false }
            return
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun dispatch() {
                val snapshot = currentRouteNetwork(appContext)
                val active = synchronized(lock) {
                    sessions.removeAll { it.get() == null }
                    sessions.mapNotNull { it.get() }
                }
                for (target in active) target.updateRouteNetwork(snapshot)
            }

            override fun onAvailable(network: Network) = dispatch()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = dispatch()
            override fun onLost(network: Network) = dispatch()
        }
        val ok = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        if (!ok) synchronized(lock) { registered = false }
    }
}

/** Only the ciphertext and its random IV leave Android Keystore's encryption boundary. */
internal class DeviceVault(private val context: Context, private val key: (Boolean) -> SecretKey = ::deviceKey) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "session.v1"))
    private val routeFile = AtomicFile(File(context.noBackupFilesDir, "route.v1"))
    // Playback, Auto and the activity may have separate vault instances.
    private companion object { val lock = Any() }

    private fun exists(target: AtomicFile) =
        target.baseFile.exists() || File(target.baseFile.path + ".bak").exists()

    private fun seal(target: AtomicFile, data: ByteArray?) {
        if (data == null) {
            target.delete()
            check(!exists(target))
            return
        }
        require(data.size in 1..SessionJournal.MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val iv = cipher.iv
        check(iv.size == 12)
        val ciphertext = cipher.doFinal(data)
        val stream = target.startWrite()
        try {
            stream.write(iv)
            stream.write(ciphertext)
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
        // AtomicFile may only log a failed rename. Confirm the new ciphertext was committed.
        val committed = target.readFully()
        check(committed.size == iv.size + ciphertext.size && iv.indices.all { committed[it] == iv[it] } &&
            ciphertext.indices.all { committed[it + iv.size] == ciphertext[it] })
    }

    private fun unseal(target: AtomicFile): ByteArray? {
        val sealed = try { target.readFully() } catch (error: java.io.FileNotFoundException) {
            if (exists(target)) throw error
            return null
        }
        require(sealed.size in 29..(SessionJournal.MAX_BYTES + 28))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    private fun write(data: ByteArray?) = seal(file, data)

    private fun read(client: String): SessionJournal {
        val bytes = unseal(file) ?: return SessionJournal.read(null, client)
        return try { SessionJournal.read(bytes, client) } finally { bytes.fill(0) }
    }

    private fun writeRoute(scope: String, config: ServerRouteConfig) {
        if (config == ServerRouteConfig()) {
            seal(routeFile, null)
            return
        }
        val bytes = JSONObject()
            .put("scope", scope)
            .put("config", config.toJson())
            .toString()
            .toByteArray()
        try { seal(routeFile, bytes) } finally { bytes.fill(0) }
    }

    private fun readRoute(): Pair<String, ServerRouteConfig>? {
        val bytes = runCatching { unseal(routeFile) }.getOrNull() ?: return null
        return try {
            val root = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            val scope = root.getString("scope")
            val config = ServerRouteConfig.fromJson(root.getJSONObject("config"))
            scope to config
        } catch (_: Exception) {
            null
        } finally {
            bytes.fill(0)
        }
    }

    fun hasStoredData() = synchronized(lock) { exists(file) }

    fun hasPhoneSession() = runCatching { load("otohari") != null }.getOrDefault(false)

    fun load(client: String): DroppedNeedle.Session? {
        val account = synchronized(lock) {
            val loaded = read(client).active ?: return@synchronized null
            val savedRoute = readRoute()
            if (savedRoute != null && savedRoute.first == loaded.offlineScope) {
                runCatching { loaded.configureRoute(savedRoute.second) }
            }
            loaded
        } ?: return null
        RouteNetworkMonitor.attach(context.applicationContext, account)
        return account
    }

    fun saveRoute(config: ServerRouteConfig, account: DroppedNeedle.Session) {
        account.configureRoute(config)
        val clean = account.routeConfig
        synchronized(lock) {
            writeRoute(account.offlineScope, clean)
        }
        RouteNetworkMonitor.attach(context.applicationContext, account)
    }

    fun pair(client: String, account: DroppedNeedle.Session, remember: Boolean) {
        synchronized(lock) {
            val journal = read(client)
            val trimmed = journal.prune(System.currentTimeMillis())
            if (RequestAlerts.preview && client == "otohari" && (!remember || journal.active?.offlineScope != account.offlineScope))
                RequestAlerts.reset(context)
            journal.pair(account, remember)
            if (remember || trimmed) journal.write(::write)
            if (remember) writeRoute(account.offlineScope, account.routeConfig)
        }
        if (remember) RouteNetworkMonitor.attach(context.applicationContext, account)
    }

    fun signOut(client: String, account: DroppedNeedle.Session, remembered: Boolean) = synchronized(lock) {
        if (remembered) {
            val journal = read(client)
            if (RequestAlerts.preview && client == "otohari" && journal.active?.offlineScope == account.offlineScope)
                RequestAlerts.reset(context)
            journal.signOut(account, System.currentTimeMillis())
            journal.write(::write)
            seal(routeFile, null)
        }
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
        if (RequestAlerts.preview) RequestAlerts.reset(context)
        seal(file, null)
        seal(routeFile, null)
    }
}
