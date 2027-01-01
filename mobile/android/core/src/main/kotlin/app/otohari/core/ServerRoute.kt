package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.URI
import java.net.UnknownHostException
import java.util.UUID

/** Concrete server route used for an outgoing request or stream. */
enum class ServerRouteKind(val label: String) {
    WAN("WAN"),
    LAN("LAN")
}

/** User preference for choosing between the primary remote (WAN) URL and optional local (LAN) URL. */
enum class ServerRouteMode(val label: String) {
    Auto("Auto"),
    LAN("LAN"),
    WAN("WAN")
}

/** High-level route status shown in Settings UI. */
enum class ServerRouteStatus(val label: String) {
    LAN("LAN"),
    WAN("WAN"),
    Auto("Auto")
}

/** Platform-independent snapshot of the device's current network path for LAN eligibility checks. */
class ServerRouteNetwork(val transport: Transport, ssid: String? = null) {
    enum class Transport { Wifi, Ethernet, Cellular, Other, Offline, Unknown }

    val ssid: String? = ssid?.trim()?.takeIf { it.isNotEmpty() }

    constructor(connection: DeviceReport.Connection, ssid: String? = null) : this(
        when (connection) {
            DeviceReport.Connection.Wifi -> Transport.Wifi
            DeviceReport.Connection.Ethernet -> Transport.Ethernet
            DeviceReport.Connection.Cellular -> Transport.Cellular
            DeviceReport.Connection.Other -> Transport.Other
            DeviceReport.Connection.Offline -> Transport.Offline
            DeviceReport.Connection.Unknown -> Transport.Unknown
        },
        ssid
    )

    val isLocalEligible: Boolean
        get() = transport == Transport.Wifi || transport == Transport.Ethernet

    fun copy(transport: Transport = this.transport, ssid: String? = this.ssid): ServerRouteNetwork =
        ServerRouteNetwork(transport, ssid)

    override fun equals(other: Any?): Boolean =
        this === other || (other is ServerRouteNetwork && transport == other.transport && ssid == other.ssid)

    override fun hashCode(): Int = 31 * transport.hashCode() + (ssid?.hashCode() ?: 0)

    override fun toString(): String = "ServerRouteNetwork(transport=$transport, ssid=$ssid)"
}

/** Per-account dual-server routing configuration (LAN URL alongside primary WAN URL). */
data class ServerRouteConfig(
    val lanURL: String? = null,
    val allowLocalHTTP: Boolean = false,
    val mode: ServerRouteMode = ServerRouteMode.Auto,
    val lanSSIDs: List<String> = emptyList(),
    val bypassProxyOnLAN: Boolean = true,
    val attachProxyOnWAN: Boolean = true,
    val probeTimeoutMs: Long = 1500L
) {
    val autoSwitch: Boolean
        get() = mode == ServerRouteMode.Auto

    fun validated(clientID: String = "otohari"): ServerRouteConfig {
        val raw = lanURL?.trim()
        val normalizedLan = if (!raw.isNullOrEmpty()) {
            validateURL(raw, allowLocalHTTP = allowLocalHTTP, clientID = clientID)
        } else {
            null
        }
        return copy(
            lanURL = normalizedLan,
            lanSSIDs = normalizeSSIDs(lanSSIDs),
            probeTimeoutMs = probeTimeoutMs.coerceIn(MIN_PROBE_TIMEOUT_MS, MAX_PROBE_TIMEOUT_MS)
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("lanURL", lanURL ?: JSONObject.NULL)
        put("allowLocalHTTP", allowLocalHTTP)
        put("mode", mode.label)
        put("lanSSIDs", JSONArray(normalizeSSIDs(lanSSIDs)))
        put("bypassProxyOnLAN", bypassProxyOnLAN)
        put("attachProxyOnWAN", attachProxyOnWAN)
        put("probeTimeoutMs", probeTimeoutMs.coerceIn(MIN_PROBE_TIMEOUT_MS, MAX_PROBE_TIMEOUT_MS))
    }

    companion object {
        private const val MIN_PROBE_TIMEOUT_MS = 250L
        private const val MAX_PROBE_TIMEOUT_MS = 10_000L
        private const val MAX_SSIDS = 16
        private const val MAX_SSID_BYTES = 64
        private val ambiguousEncoding = Regex("%(2f|2e|5c|25)", RegexOption.IGNORE_CASE)

        fun normalizeSSIDs(items: List<String>): List<String> {
            val seen = LinkedHashSet<String>()
            for (raw in items) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.toByteArray(Charsets.UTF_8).size > MAX_SSID_BYTES) continue
                seen.add(trimmed)
                if (seen.size == MAX_SSIDS) break
            }
            return seen.toList()
        }

        fun parseSSIDs(text: String): List<String> =
            normalizeSSIDs(text.split(',', '\n'))

        fun validateURL(raw: String, allowLocalHTTP: Boolean = false, clientID: String = "otohari"): String {
            val input = raw.trim().trimEnd('/')
            require(input.isNotEmpty() && !input.contains('\\'))
            val uri = URI(input)
            require(!uri.host.isNullOrEmpty())
            require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
            require(uri.port == -1 || uri.port in 1..65535)
            val rawPath = uri.rawPath.orEmpty()
            require(!ambiguousEncoding.containsMatchIn(rawPath))
            require(rawPath.split('/').filter { it.isNotEmpty() }.all { part ->
                part != "." && part != ".." && part.none { c -> c in "/\\%" }
            })
            val url = input.toHttpUrl()
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            require(url.pathSegments.filter { it.isNotEmpty() }.all { part ->
                part != "." && part != ".." && part.none { c -> c in "/\\%" }
            })
            require(
                url.isHttps ||
                    (allowLocalHTTP && DroppedNeedle.isLocalHttpAllowed(clientID) && ServerAddress.localHttp(input))
            )
            return url.toString().trimEnd('/')
        }

        fun fromJson(json: JSONObject): ServerRouteConfig {
            val lan = (json.opt("lanURL") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val modeName = json.opt("mode") as? String
            val mode = ServerRouteMode.entries.firstOrNull { it.label == modeName } ?: ServerRouteMode.Auto
            val ssidsArray = json.optJSONArray("lanSSIDs")
            val ssids = buildList {
                if (ssidsArray != null) {
                    for (i in 0 until ssidsArray.length()) {
                        (ssidsArray.opt(i) as? String)?.let(::add)
                    }
                }
            }
            return ServerRouteConfig(
                lanURL = lan,
                allowLocalHTTP = json.optBoolean("allowLocalHTTP", false),
                mode = mode,
                lanSSIDs = normalizeSSIDs(ssids),
                bypassProxyOnLAN = json.optBoolean("bypassProxyOnLAN", true),
                attachProxyOnWAN = json.optBoolean("attachProxyOnWAN", true),
                probeTimeoutMs = json.optLong("probeTimeoutMs", 1500L).coerceIn(MIN_PROBE_TIMEOUT_MS, MAX_PROBE_TIMEOUT_MS)
            )
        }
    }
}

/** Observable routing state exposed to Settings UI and diagnostics. */
data class ServerRouteState(
    val mode: ServerRouteMode,
    val activeRoute: ServerRouteKind,
    val status: ServerRouteStatus,
    val remoteURL: String,
    val lanURL: String?,
    val activeURL: String,
    val network: ServerRouteNetwork,
    val lanReachable: Boolean?,
    val fallbackActive: Boolean,
    val usingProxyHeaders: Boolean,
    val lastError: String?
) {
    val activeAddress: String
        get() = activeURL

    val remoteAddress: String
        get() = remoteURL

    val lanAddress: String?
        get() = lanURL

    val badgeTitle: String
        get() {
            if (lanURL == null) return ServerRouteKind.WAN.label
            return when (mode) {
                ServerRouteMode.LAN -> ServerRouteKind.LAN.label
                ServerRouteMode.WAN -> ServerRouteKind.WAN.label
                ServerRouteMode.Auto -> "${ServerRouteStatus.Auto.label} · ${activeRoute.label}"
            }
        }
}

/** Result of an explicit or automatic reachability check. */
data class ServerRouteProbeResult(
    val route: ServerRouteKind,
    val url: String,
    val reachable: Boolean,
    val statusCode: Int?,
    val errorMessage: String?
)

/** Thread-safe per-session router shared across all consumers of a `DroppedNeedle.Session`. */
internal class ServerRouteController(
    private val remoteURL: HttpUrl,
    private val clientID: String,
    private val token: String,
    private val remoteProxy: AccessProxy?,
    private val liveEvents: Boolean,
    private val fetch: suspend (Request, Long) -> Reply,
    private val now: () -> Long,
    private val cooldownMs: Long = 30_000L
) {
    private sealed interface LANHealth {
        data object Unknown : LANHealth
        data object Reachable : LANHealth
        data class Unreachable(val untilMs: Long) : LANHealth
    }

    private val lock = Any()
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var _config = ServerRouteConfig()
    private var _lanURL: HttpUrl? = null
    private var lanProxy: AccessProxy? = null
    private var _network = ServerRouteNetwork(ServerRouteNetwork.Transport.Unknown)
    private var health: LANHealth = LANHealth.Unknown
    private var _lastError: String? = null
    private val observers = LinkedHashMap<UUID, (ServerRouteState) -> Unit>()
    private var inFlightProbe: Deferred<ServerRouteProbeResult>? = null

    private val connectionTests = mutableSetOf<Deferred<ServerRouteProbeResult>>()

    @Volatile var offlineOnly = false
        set(value) {
            val pending = synchronized(lock) {
                field = value
                if (!value) return
                val tasks = listOfNotNull(inFlightProbe) + connectionTests
                inFlightProbe = null
                tasks
            }
            pending.forEach { it.cancel() }
        }

    private val _stateFlow = MutableStateFlow(buildStateLocked(now()))
    val stateFlow: StateFlow<ServerRouteState> = _stateFlow.asStateFlow()

    val config: ServerRouteConfig
        get() = synchronized(lock) { _config }

    val state: ServerRouteState
        get() = synchronized(lock) { buildStateLocked(now()) }

    val activeBaseURL: HttpUrl
        get() = synchronized(lock) {
            val kind = resolvedRouteKindLocked()
            if (kind == ServerRouteKind.LAN) (_lanURL ?: remoteURL) else remoteURL
        }

    fun observe(handler: (ServerRouteState) -> Unit): UUID {
        val id = UUID.randomUUID()
        val snapshot = synchronized(lock) {
            observers[id] = handler
            buildStateLocked(now())
        }
        handler(snapshot)
        return id
    }

    fun removeObserver(id: UUID) {
        synchronized(lock) {
            observers.remove(id)
        }
    }

    fun configure(next: ServerRouteConfig) {
        val clean = next.validated(clientID = clientID)
        val parsedLAN = clean.lanURL?.toHttpUrl()
        val newLANProxy = if (parsedLAN != null && parsedLAN.isHttps && remoteProxy != null) {
            val record = remoteProxy.vaultRecord()
            AccessProxy(parsedLAN, record.getString("id"), record.getString("secret"))
        } else {
            null
        }

        val (snapshot, list) = synchronized(lock) {
            val oldConfig = _config
            _config = clean
            _lanURL = parsedLAN
            lanProxy = newLANProxy
            if (oldConfig.lanURL != clean.lanURL ||
                oldConfig.lanSSIDs != clean.lanSSIDs ||
                oldConfig.mode != clean.mode ||
                oldConfig.bypassProxyOnLAN != clean.bypassProxyOnLAN ||
                oldConfig.allowLocalHTTP != clean.allowLocalHTTP
            ) {
                health = LANHealth.Unknown
                _lastError = null
                inFlightProbe?.cancel()
                inFlightProbe = null
            }
            val built = buildStateLocked(now())
            _stateFlow.value = built
            built to observers.values.toList()
        }
        for (handler in list) handler(snapshot)
    }

    fun updateNetwork(network: ServerRouteNetwork) {
        var shouldWarmProbe = false
        val result: Pair<ServerRouteState, List<(ServerRouteState) -> Unit>>? = synchronized(lock) {
            if (_network == network) return@synchronized null
            val wasEligible = isNetworkEligibleForLANLocked(_network)
            _network = network
            val nowEligible = isNetworkEligibleForLANLocked(network)
            if (!nowEligible) {
                _lastError = null
                inFlightProbe?.cancel()
                inFlightProbe = null
            } else if (!wasEligible) {
                health = LANHealth.Unknown
                _lastError = null
                shouldWarmProbe = liveEvents && !offlineOnly && _lanURL != null && _config.mode == ServerRouteMode.Auto
            }
            val built = buildStateLocked(now())
            _stateFlow.value = built
            built to observers.values.toList()
        }
        if (result == null) return
        val (snapshot, list) = result
        for (handler in list) handler(snapshot)
        if (shouldWarmProbe) {
            probeScope.launch { runCatching { probeLANIfNeeded() } }
        }
    }

    fun prepareRequest(request: Request, schemaProbe: Boolean = false): Request {
        val (kind, snapshotConfig, targetLAN, activeLANProxy) = synchronized(lock) {
            RouteSnapshot(
                resolvedRouteKindLocked(),
                _config,
                _lanURL,
                lanProxy
            )
        }
        return prepareRequest(
            request = request,
            route = kind,
            remoteURL = remoteURL,
            lanURL = targetLAN,
            config = snapshotConfig,
            remoteProxy = remoteProxy,
            lanProxy = activeLANProxy,
            schemaProbe = schemaProbe
        )
    }

    fun prepareReplayRequest(request: Request): Request = prepareRequest(request, schemaProbe = false)

    suspend fun execute(
        request: Request,
        limit: Long,
        schemaProbe: Boolean = false,
        logout: Boolean = false
    ): Reply {
        // Logout is an explicit user action, even in offline mode. Never warm the route for it offline.
        suspend fun dispatch(call: Request): Reply {
            currentCoroutineContext().ensureActive()
            if (offlineOnly && !logout) throw ConnectException("Offline mode")
            return fetch(call, limit)
        }
        if (!targetsServer(request.url)) {
            return dispatch(request)
        }

        val (snapshotConfig, targetLAN, activeLANProxy, eligible) = synchronized(lock) {
            ExecutionSnapshot(
                _config,
                _lanURL,
                lanProxy,
                isNetworkEligibleForLANLocked(_network)
            )
        }

        if (targetLAN == null) {
            val call = prepareRequest(
                request, ServerRouteKind.WAN, remoteURL, null,
                snapshotConfig, remoteProxy, null, schemaProbe
            )
            return dispatch(call)
        }

        when (snapshotConfig.mode) {
            ServerRouteMode.WAN -> {
                val call = prepareRequest(
                    request, ServerRouteKind.WAN, remoteURL, targetLAN,
                    snapshotConfig, remoteProxy, activeLANProxy, schemaProbe
                )
                return dispatch(call)
            }
            ServerRouteMode.LAN -> {
                val call = prepareRequest(
                    request, ServerRouteKind.LAN, remoteURL, targetLAN,
                    snapshotConfig, remoteProxy, activeLANProxy, schemaProbe
                )
                return dispatch(call)
            }
            ServerRouteMode.Auto -> {
                if (!eligible) {
                    val call = prepareRequest(
                        request, ServerRouteKind.WAN, remoteURL, targetLAN,
                        snapshotConfig, remoteProxy, activeLANProxy, schemaProbe
                    )
                    return dispatch(call)
                }

                probeLANIfNeeded()

                val (active, latestConfig, latestLAN, latestLANProxy) = synchronized(lock) {
                    RouteSnapshot(
                        resolvedRouteKindLocked(),
                        _config,
                        _lanURL,
                        lanProxy
                    )
                }

                if (active != ServerRouteKind.LAN || latestLAN == null) {
                    val call = prepareRequest(
                        request, ServerRouteKind.WAN, remoteURL, latestLAN,
                        latestConfig, remoteProxy, latestLANProxy, schemaProbe
                    )
                    return dispatch(call)
                }

                val lanCall = prepareRequest(
                    request, ServerRouteKind.LAN, remoteURL, latestLAN,
                    latestConfig, remoteProxy, latestLANProxy, schemaProbe
                )
                val reply = try {
                    dispatch(lanCall)
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (offlineOnly || error is SessionExpired || error is LinkFailure) throw error
                    markLANUnreachable(latestLAN, error.message ?: "LAN unreachable")
                    if (!lanCall.safeToReplay && !error.beforeSend) throw error
                    null
                }
                if (reply != null) {
                    if (reply.status !in 502..504) return reply
                    markLANUnreachable(latestLAN, "HTTP ${reply.status}")
                    // An upstream timeout may follow a committed write, including playback/stop.
                    if (!lanCall.safeToReplay) return reply
                }
                // A failed WAN fallback must never enter the LAN catch and issue a third request.
                val wanCall = prepareRequest(
                    request, ServerRouteKind.WAN, remoteURL, latestLAN,
                    latestConfig, remoteProxy, latestLANProxy, schemaProbe
                )
                return dispatch(wanCall)
            }
        }
    }

    suspend fun testConnection(): ServerRouteProbeResult = coroutineScope {
        // Explicit tests can include a LAN probe and a WAN fallback. Stop both on offline mode.
        val test = async(start = CoroutineStart.LAZY) { testRoutes() }
        synchronized(lock) {
            if (offlineOnly) test.cancel() else connectionTests.add(test)
        }
        try {
            test.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            val snapshot = state
            ServerRouteProbeResult(snapshot.activeRoute, snapshot.activeURL, false, null, "Offline mode is enabled.")
        } finally {
            synchronized(lock) { connectionTests.remove(test) }
        }
    }

    private suspend fun testRoutes(): ServerRouteProbeResult {
        val (snapshotConfig, targetLAN, eligible) = synchronized(lock) {
            Triple(_config, _lanURL, isNetworkEligibleForLANLocked(_network))
        }

        if (targetLAN != null && (snapshotConfig.mode == ServerRouteMode.LAN ||
                (snapshotConfig.mode == ServerRouteMode.Auto && eligible))
        ) {
            val lanResult = runProbe(ServerRouteKind.LAN, targetLAN)
            if (lanResult.reachable) return lanResult
            if (snapshotConfig.mode == ServerRouteMode.Auto) {
                val wanResult = runProbe(ServerRouteKind.WAN, remoteURL)
                if (wanResult.reachable) {
                    return ServerRouteProbeResult(
                        route = ServerRouteKind.WAN,
                        url = normalizedBaseString(remoteURL),
                        reachable = true,
                        statusCode = wanResult.statusCode,
                        errorMessage = lanResult.errorMessage?.let { "LAN unreachable ($it); using WAN." }
                    )
                }
            }
            return lanResult
        }

        return runProbe(ServerRouteKind.WAN, remoteURL)
    }

    private suspend fun probeLANIfNeeded() {
        val task = synchronized(lock) {
            val target = _lanURL ?: return
            if (offlineOnly || _config.mode != ServerRouteMode.Auto || !isNetworkEligibleForLANLocked(_network)) return
            // A foreground request may have finished before the warm task got a chance to start.
            when (val current = health) {
                LANHealth.Reachable -> return
                is LANHealth.Unreachable -> if (now() < current.untilMs) return
                LANHealth.Unknown -> Unit
            }
            // Own the actual fetch so a policy change cancels the transport as well as its waiters.
            inFlightProbe ?: probeScope.async(start = CoroutineStart.LAZY) {
                runProbe(ServerRouteKind.LAN, target)
            }.also { created ->
                inFlightProbe = created
                created.invokeOnCompletion {
                    synchronized(lock) {
                        if (inFlightProbe === created) inFlightProbe = null
                    }
                }
            }
        }
        try {
            task.await()
        } catch (_: CancellationException) {
            // Configuration or offline state changed. Re-evaluate before dispatch, unless the caller left.
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun runProbe(route: ServerRouteKind, baseURL: HttpUrl): ServerRouteProbeResult {
        val (snapshotConfig, targetLAN, activeLANProxy) = synchronized(lock) {
            Triple(_config, _lanURL, lanProxy)
        }

        val probeURL = baseURL.newBuilder().addPathSegments("api/v3/version").build()
        val head = prepareRequest(
            request = Request.Builder()
                .url(probeURL)
                .head()
                .header("Authorization", "Bearer $token")
                .header("Cache-Control", "no-cache")
                .build(),
            route = route,
            remoteURL = remoteURL,
            lanURL = targetLAN,
            config = snapshotConfig,
            remoteProxy = remoteProxy,
            lanProxy = activeLANProxy
        )

        val baseAddress = normalizedBaseString(baseURL)
        fun unavailable() = ServerRouteProbeResult(route, baseAddress, false, null, "Offline mode is enabled.")
        if (offlineOnly) return unavailable()
        return try {
            withTimeout(snapshotConfig.probeTimeoutMs) {
                suspend fun issue(call: Request): Reply {
                    currentCoroutineContext().ensureActive()
                    if (offlineOnly) throw ConnectException("Offline mode")
                    return fetch(call, 4096L).also { currentCoroutineContext().ensureActive() }
                }
                val first = issue(head)
                val reply = if (first.status == 405) issue(head.newBuilder().get().build()) else first
                if (offlineOnly) return@withTimeout unavailable()
                if (reply.status in 200..299) {
                    if (route == ServerRouteKind.LAN) markLANReachable(baseURL)
                    ServerRouteProbeResult(route, baseAddress, true, reply.status, null)
                } else {
                    val message = "HTTP ${reply.status}"
                    if (route == ServerRouteKind.LAN) markLANUnreachable(baseURL, message)
                    ServerRouteProbeResult(route, baseAddress, false, reply.status, message)
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (offlineOnly) return unavailable()
            val message = timeout.message ?: "Timed out"
            if (route == ServerRouteKind.LAN) markLANUnreachable(baseURL, message)
            ServerRouteProbeResult(route, baseAddress, false, null, message)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: SessionExpired) {
            val message = "Authentication rejected on ${route.label}."
            if (route == ServerRouteKind.LAN) markLANUnreachable(baseURL, message)
            ServerRouteProbeResult(route, baseAddress, false, 401, message)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (offlineOnly) return unavailable()
            val message = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Connection failed"
            if (route == ServerRouteKind.LAN) markLANUnreachable(baseURL, message)
            ServerRouteProbeResult(route, baseAddress, false, null, message)
        }
    }

    private fun markLANReachable(forLanUrl: HttpUrl) {
        val result = synchronized(lock) {
            if (_lanURL != forLanUrl) return
            health = LANHealth.Reachable
            _lastError = null
            val built = buildStateLocked(now())
            _stateFlow.value = built
            built to observers.values.toList()
        }
        for (handler in result.second) handler(result.first)
    }

    private fun markLANUnreachable(forLanUrl: HttpUrl, error: String) {
        val result = synchronized(lock) {
            if (_lanURL != forLanUrl) return
            health = LANHealth.Unreachable(now() + cooldownMs)
            _lastError = error
            val built = buildStateLocked(now())
            _stateFlow.value = built
            built to observers.values.toList()
        }
        for (handler in result.second) handler(result.first)
    }

    private fun isNetworkEligibleForLANLocked(network: ServerRouteNetwork): Boolean {
        if (_lanURL == null) return false
        return when (network.transport) {
            ServerRouteNetwork.Transport.Cellular,
            ServerRouteNetwork.Transport.Offline,
            ServerRouteNetwork.Transport.Other -> false
            ServerRouteNetwork.Transport.Ethernet -> true
            ServerRouteNetwork.Transport.Wifi -> {
                if (_config.lanSSIDs.isEmpty()) true
                else network.ssid != null && network.ssid in _config.lanSSIDs
            }
            ServerRouteNetwork.Transport.Unknown -> _config.lanSSIDs.isEmpty()
        }
    }

    private fun resolvedRouteKindLocked(): ServerRouteKind {
        if (_lanURL == null) return ServerRouteKind.WAN
        return when (_config.mode) {
            ServerRouteMode.WAN -> ServerRouteKind.WAN
            ServerRouteMode.LAN -> ServerRouteKind.LAN
            ServerRouteMode.Auto -> {
                if (!isNetworkEligibleForLANLocked(_network)) return ServerRouteKind.WAN
                when (health) {
                    LANHealth.Reachable -> ServerRouteKind.LAN
                    LANHealth.Unknown, is LANHealth.Unreachable -> ServerRouteKind.WAN
                }
            }
        }
    }

    private fun buildStateLocked(currentTime: Long): ServerRouteState {
        val active = resolvedRouteKindLocked()
        val activeURL = if (active == ServerRouteKind.LAN) (_lanURL ?: remoteURL) else remoteURL
        val status = if (_lanURL == null) {
            ServerRouteStatus.WAN
        } else {
            when (_config.mode) {
                ServerRouteMode.Auto -> ServerRouteStatus.Auto
                ServerRouteMode.LAN -> ServerRouteStatus.LAN
                ServerRouteMode.WAN -> ServerRouteStatus.WAN
            }
        }

        val lanReachable = when (health) {
            LANHealth.Unknown -> null
            LANHealth.Reachable -> true
            is LANHealth.Unreachable -> false
        }

        val eligible = isNetworkEligibleForLANLocked(_network)
        val fallbackActive = _lanURL != null &&
            _config.mode == ServerRouteMode.Auto &&
            eligible &&
            active == ServerRouteKind.WAN &&
            lanReachable == false

        val usingProxyHeaders = when (active) {
            ServerRouteKind.WAN -> _config.attachProxyOnWAN && remoteProxy != null
            ServerRouteKind.LAN -> !_config.bypassProxyOnLAN && lanProxy != null
        }

        return ServerRouteState(
            mode = _config.mode,
            activeRoute = active,
            status = status,
            remoteURL = normalizedBaseString(remoteURL),
            lanURL = _lanURL?.let(::normalizedBaseString),
            activeURL = normalizedBaseString(activeURL),
            network = _network,
            lanReachable = lanReachable,
            fallbackActive = fallbackActive,
            usingProxyHeaders = usingProxyHeaders,
            lastError = _lastError
        )
    }

    private fun targetsServer(url: HttpUrl): Boolean {
        val lan = synchronized(lock) { _lanURL }
        return relativeSuffix(url, remoteURL) != null ||
            (lan != null && relativeSuffix(url, lan) != null)
    }

    private data class RouteSnapshot(
        val kind: ServerRouteKind,
        val config: ServerRouteConfig,
        val lanURL: HttpUrl?,
        val lanProxy: AccessProxy?
    )

    private data class ExecutionSnapshot(
        val config: ServerRouteConfig,
        val lanURL: HttpUrl?,
        val lanProxy: AccessProxy?,
        val eligible: Boolean
    )

    companion object {
        private const val HEADER_PROXY_ID = "CF-Access-Client-Id"
        private const val HEADER_PROXY_SECRET = "CF-Access-Client-Secret"

        private fun normalizedBaseString(url: HttpUrl): String = url.toString().trimEnd('/')

        private fun relativeSuffix(url: HttpUrl, base: HttpUrl): String? {
            val urlString = url.toString().trimEnd('/')
            val baseString = normalizedBaseString(base)
            if (urlString == baseString) return ""
            val fullUrl = url.toString()
            if (fullUrl.startsWith("$baseString/") || fullUrl.startsWith("$baseString?")) {
                return fullUrl.substring(baseString.length)
            }
            return null
        }

        private fun attachSchemaHeaders(request: Request, proxy: AccessProxy): Request {
            val schema = proxy.schema()
            if (request.url != schema.url || request.header("Authorization") != null) return request
            val id = schema.header(HEADER_PROXY_ID) ?: return request
            val secret = schema.header(HEADER_PROXY_SECRET) ?: return request
            return request.newBuilder()
                .header(HEADER_PROXY_ID, id)
                .header(HEADER_PROXY_SECRET, secret)
                .build()
        }

        internal fun prepareRequest(
            request: Request,
            route: ServerRouteKind,
            remoteURL: HttpUrl,
            lanURL: HttpUrl?,
            config: ServerRouteConfig,
            remoteProxy: AccessProxy?,
            lanProxy: AccessProxy?,
            schemaProbe: Boolean = false
        ): Request {
            val suffix = relativeSuffix(request.url, remoteURL)
                ?: lanURL?.let { relativeSuffix(request.url, it) }
                ?: return request

            val targetBase = if (route == ServerRouteKind.LAN) (lanURL ?: remoteURL) else remoteURL
            val rewrittenUrl = (normalizedBaseString(targetBase) + suffix).toHttpUrl()
            var out = request.newBuilder()
                .url(rewrittenUrl)
                .removeHeader(HEADER_PROXY_ID)
                .removeHeader(HEADER_PROXY_SECRET)
                .build()

            val activeProxy = when (route) {
                ServerRouteKind.WAN -> if (config.attachProxyOnWAN) remoteProxy else null
                ServerRouteKind.LAN -> if (!config.bypassProxyOnLAN && targetBase.isHttps) lanProxy else null
            }
            if (activeProxy != null) {
                out = if (schemaProbe) attachSchemaHeaders(out, activeProxy) else activeProxy.attach(out)
            }
            return out
        }

        private val Request.safeToReplay: Boolean
            get() = method == "GET" || method == "HEAD"

        private val IOException.beforeSend: Boolean
            get() = this is UnknownHostException || this is ConnectException || this is NoRouteToHostException
    }
}
