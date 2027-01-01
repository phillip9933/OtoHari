package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class Track @JvmOverloads constructor(val id: String, val title: String, val artist: String, val album: String, val albumId: String, val durationSeconds: Double? = null,
                 val loudness: Loudness = Loudness(), val seed: RadioSeed? = null,
                 val trackNumber: Int? = null, val discNumber: Int? = null,
                 val artistId: String? = null, val dateAdded: Double? = null,
                 val albumArtistId: String? = null, val albumArtistName: String? = null,
                 val year: Int? = null, val format: String? = null, internal val playlistArt: String? = null,
                 val sourceAudio: SourceAudio? = null, val membership: AlbumPlace? = null) {
    // Keep prefetch hits across small timing differences from codec padding.
    // A changed source or a materially different decoder timeline needs new peaks.
    fun waveformKey(durationMs: Long): String {
        val expected = durationSeconds?.takeIf { it > 0 && it <= 604800 }?.let { (it * 1000).toLong() }
        val measured = expected?.takeIf { durationMs in (it - 250)..(it + 250) } ?: durationMs
        val audio = sourceAudio
        return listOf("wave3", id, expected ?: measured, measured, format.orEmpty(), audio?.bytes ?: 0L,
            audio?.sampleRate ?: 0, audio?.depth ?: 0, audio?.channels ?: 0).joinToString("/")
    }

    // Slashes cannot occur in a library ID. Missing albums must not share a bitmap.
    val artworkId: String get() = when {
        playlistArt != null && playlistArt != "album:$albumId" -> "/art/$playlistArt"
        albumId.isNotBlank() -> albumId
        else -> "/track/$id"
    }
}
data class TrackPage(val tracks: List<Track>, val next: String?, val dailyMix: Pin? = null, val mix: DailyMix? = null,
                     val serverPlays: Map<String, Long> = emptyMap(), val playlistOrder: List<PlaylistSlot>? = null,
                     val extent: QueueExtent? = null,
                     val listenBrainzCounts: Map<String, Long> = emptyMap()) {
    internal var approvalAlbums: List<Pick> = emptyList()
    internal var playStats: JSONObject? = null
    // The complete server order (including unplayable rows) belongs to this exact page.
    var playlistDocument: PlaylistDocument? = null
        internal set
}
class Approval(val code: String, val address: String, val qr: String)
class LinkFailure(val explanation: String) : IOException(explanation)
class SessionExpired : IOException()

private val http = OkHttpClient.Builder().addNetworkInterceptor(app.otohari.core.ServerAddress.localRoute)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .cookieJar(okhttp3.CookieJar.NO_COOKIES).callTimeout(15, TimeUnit.SECONDS).build()
private val jamEvents = http.newBuilder().callTimeout(0, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS).build()
private val replayHttp = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

internal class Reply @JvmOverloads constructor(val status: Int, val bytes: ByteArray, val type: String = "",
                     val skippedTracks: Int? = null) {
    fun json() = JSONObject(bytes.decodeToString())
}

private object SectionRegistryRequest

private suspend fun fetch(request: Request, limit: Long) = withContext(Dispatchers.IO) {
    val call = http.newCall(request)
    if (request.tag(Loudness::class.java) != null) call.timeout().timeout(5, TimeUnit.SECONDS)
    if (request.tag(SectionRegistryRequest::class.java) != null) call.timeout().timeout(2500, TimeUnit.MILLISECONDS)
    // Job cancellation (including route probe timeout) must also stop the blocking OkHttp call.
    suspendCancellableCoroutine<Reply> { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        if (continuation.isActive) continuation.resumeWith(runCatching {
            call.execute().use { response ->
                if (response.code == 401 && request.header("Authorization") != null) throw SessionExpired()
                val source = response.body?.source() ?: throw IOException()
                if (source.request(limit + 1)) throw IOException("Oversized response")
                Reply(response.code, source.readByteArray(), response.header("Content-Type").orEmpty(),
                    response.header("X-DroppedNeedle-Skipped-Tracks")?.toIntOrNull()?.takeIf { it >= 0 })
            }
        })
    }
}

private const val gallerySite = "https://phillip9933.github.io/OtoHari-Community/"
private const val galleryRelease = "https://github.com/phillip9933/OtoHari-Community/releases/download/gallery/"
private val galleryFilename = Regex("[A-Za-z0-9_-]{1,180}\\.json")

internal fun galleryURL(path: String): String? = when {
    path.startsWith("files/") && galleryFilename.matches(path.removePrefix("files/")) -> gallerySite + path
    path.startsWith(galleryRelease) && galleryFilename.matches(path.removePrefix(galleryRelease)) -> path
    else -> null
}

// Release downloads redirect once to a signed asset in the Community repository.
// Never follow a catalog redirect or forward a DN session, cookies or proxy credentials.
private val galleryAsset = Regex(
    """https://release-assets\.githubusercontent\.com/github-production-release-asset/1494496880/[a-fA-F0-9-]{36}(\?[^#\\\s]*)?""")
internal fun galleryRedirect(location: String) = galleryAsset.matches(location)

internal suspend fun fetchGalleryFile(path: String, limit: Long): ByteArray = withContext(Dispatchers.IO) {
    val url = if (path == "catalog.json") gallerySite + path else galleryURL(path) ?: throw IOException()
    val request = Request.Builder().url(url).get().build()
    val redirect = http.newCall(request).execute().use { response ->
        if (response.code == 200) {
            val source = response.body?.source() ?: throw IOException()
            if (source.request(limit + 1)) throw IOException("Oversized response")
            return@withContext source.readByteArray()
        }
        if (response.code != 302 || !url.startsWith(galleryRelease)) throw IOException()
        response.header("Location")?.takeIf(::galleryRedirect) ?: throw IOException()
    }
    coroutineContext.ensureActive()
    val reply = fetch(Request.Builder().url(redirect).get().build(), limit)
    if (reply.status != 200) throw IOException()
    reply.bytes
}

class DroppedNeedle private constructor(
    address: String,
    private val clientID: String,
    private val request: suspend (Request, Long) -> Reply,
    private val clock: () -> Long,
    private val wait: suspend (Long) -> Unit,
    private val proxy: AccessProxy?,
    private val offlineCalls: okhttp3.Call.Factory = replayHttp,
    private val liveEvents: Boolean = false,
    allowLocalHttp: Boolean = false
) {
    internal constructor(address: String, clientID: String, request: suspend (Request, Long) -> Reply,
                         clock: () -> Long, wait: suspend (Long) -> Unit) :
        this(address, clientID, request, clock, wait, null)

    internal constructor(address: String, clientID: String, request: suspend (Request, Long) -> Reply,
                         clock: () -> Long, wait: suspend (Long) -> Unit, offlineCalls: okhttp3.Call.Factory) :
        this(address, clientID, request, clock, wait, null, offlineCalls)

    constructor(address: String, clientID: String) : this(address, clientID, ::fetch, { System.nanoTime() / 1_000_000 }, { delay(it) }, null, liveEvents = true)

    companion object {
        /** Direct phone or TV installation only, after explicit agreement in the connection form. */
        fun localPhone(address: String) = localDevice(address, "otohari", ::fetch)

        fun localDevice(address: String, clientID: String) = localDevice(address, clientID, ::fetch)

        internal fun localPhone(address: String, transport: suspend (Request, Long) -> Reply): DroppedNeedle =
            localDevice(address, "otohari", transport)

        internal fun localDevice(address: String, clientID: String, transport: suspend (Request, Long) -> Reply): DroppedNeedle {
            require(!libraryOnly && (clientID == "otohari" || clientID == "otohari-tv") && ServerAddress.localHttp(address))
            return DroppedNeedle(address, clientID, transport, { System.nanoTime() / 1_000_000 },
                { delay(it) }, null, liveEvents = true, allowLocalHttp = true)
        }

        // The Play application turns this on once, before starting any UI, services or jobs.
        // This is process policy, never a flag read from a saved account or the server.
        @Volatile private var libraryOnly = false
        fun restrictToLibraryMedia() { libraryOnly = true }
        internal fun isLocalHttpAllowed(clientID: String) =
            !libraryOnly && (clientID == "otohari" || clientID == "otohari-tv")

        // A route switch can change the server prefix after endpoint() builds this URL.
        // Inspect the request itself so Play policy is independent of WAN / LAN path depth.
        internal fun acquisitionURL(url: HttpUrl): Boolean {
            val path = url.pathSegments
            return path.indices.any { index ->
                path[index] == "api" && path.getOrNull(index + 1) == "v3" && acquisitionRoute(path.drop(index + 2))
            }
        }

        internal fun acquisitionRoute(path: List<String>): Boolean = when (path.firstOrNull()) {
            "requests" -> path != listOf("requests", "personal-mix", "refresh")
            "downloads", "acquire" -> true
            "playlists" -> path.getOrNull(2) in setOf("request-state", "request-missing", "request-tracks") ||
                path.getOrNull(2) == "tracks" && path.getOrNull(4) == "request-song"
            else -> false
        }

        /** Called only with authenticated bytes from this installation's private store. */
        fun restore(bytes: ByteArray, clientID: String): Session {
            val saved = JSONObject(bytes.decodeToString())
            require(saved.getString("client") == clientID)
            val token = saved.getString("token")
            require(token.matches(Regex("[!-~]{1,8192}")))
            val server = saved.getString("server")
            val client = if ((clientID == "otohari" || clientID == "otohari-tv") && saved.opt("localHttpAddress") == server)
                localDevice(server, clientID) else DroppedNeedle(server, clientID)
            val configured = if (!saved.has("proxy")) client else saved.getJSONObject("proxy").let {
                client.withProxy(it.get("id") as String, it.get("secret") as String)
            }
            val session = configured.Session(token, saved.getString("device"))
            saved.optJSONObject("route")?.let { routeJson ->
                runCatching { session.configureRoute(ServerRouteConfig.fromJson(routeJson)) }
            }
            return session
        }
    }

    private val base = address.trim().trimEnd('/').toHttpUrl().also {
        require(it.isHttps || allowLocalHttp && (clientID == "otohari" || clientID == "otohari-tv") && !libraryOnly && ServerAddress.localHttp(address))
        require(it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null)
        require(it.pathSegments.none { part -> part.any { c -> c in "/\\%" } })
    }
    val serverAddress: String get() = base.toString()
    fun withProxy(id: String, secret: String) =
        DroppedNeedle(serverAddress, clientID, request, clock, wait, AccessProxy(base, id, secret), offlineCalls, liveEvents)

    private fun api(call: Request) = proxy?.attach(call) ?: call
    private suspend fun signInRequest(call: Request, limit: Long) = request(api(call), limit)
    private fun endpoint(path: String) = base.newBuilder().addPathSegments("api/v3/$path")
    private suspend fun post(action: String, fields: Map<String, String>): Reply {
        val form = FormBody.Builder().add("client_id", clientID)
        fields.forEach { (key, value) -> form.add(key, value) }
        return signInRequest(Request.Builder().url(endpoint("auth/app-connect/$action").build())
            .post(form.build()).build(), 32_768)
    }

    private suspend fun providers(registration: String = clientID): Reply {
        val url = endpoint("auth/providers").addQueryParameter("client_id", registration).build()
        val response = signInRequest(Request.Builder().url(url).build(), 65_536)
        if (response.status in 300..399 || response.status == 401 || response.status == 403 ||
            response.type.substringBefore(';').trim().equals("text/html", ignoreCase = true)) {
            throw LinkFailure(if (proxy == null) "Couldn’t reach DN. Check the server address and whether it needs proxy authentication."
                else "Couldn’t reach DN. Check the server address and proxy service token.")
        }
        return response
    }

    enum class PasswordMethod(val label: String, internal val path: String) {
        Local("DroppedNeedle", "auth/login"), Jellyfin("Jellyfin", "auth/jellyfin/login")
    }

    /** Bound to the checked server origin and base path checked before opening the password form. */
    inner class PasswordOptions internal constructor(private val local: Boolean, private val jellyfin: Boolean) {
        val address get() = base.toString()
        val choices get() = PasswordMethod.entries.filter { if (it == PasswordMethod.Local) local else jellyfin }

        suspend fun signIn(method: PasswordMethod, username: String, password: String, name: String): Session {
            if (method !in choices) throw LinkFailure("This sign-in method is unavailable.")
            if (username.isBlank() || password.isEmpty()) throw LinkFailure("Enter your username and password.")
            val body = JSONObject().put("username", username).put("password", password).put("transport", "bearer")
                .toString().toRequestBody("application/json".toMediaType())
            coroutineContext.ensureActive()
            val reply = signInRequest(Request.Builder().url(endpoint(method.path).build()).post(body).build(), 65536)
            when (reply.status) {
                401 -> throw LinkFailure("Check your username and password.")
                403 -> throw LinkFailure("This sign-in method is unavailable.")
                429 -> throw LinkFailure("Too many attempts. Try again later.")
                200 -> Unit
                else -> throw LinkFailure("Couldn’t sign in. Check your server.")
            }
            val token = reply.json().opt("token") as? String
            if (token == null || !token.matches(Regex("[!-~]{1,8192}"))) throw LinkFailure("No valid session was returned.")
            return Session(token, name)
        }
    }

    suspend fun passwordOptions(): PasswordOptions {
        val response = providers()
        if (response.status != 200) throw LinkFailure("Couldn’t check sign-in options.")
        val fields = response.json()
        val options = PasswordOptions(fields.opt("local") == true, fields.opt("jellyfin") == true)
        if (options.choices.isEmpty()) throw LinkFailure("Password sign-in isn’t available on this server.")
        return options
    }

    enum class PhoneMethod { Code, Browser, Plex, Password }

    /** All options belong to the same checked address, proxy and provider response. */
    inner class Pairing internal constructor(val usesPlex: Boolean, val offersBrowser: Boolean = false,
        val passwords: PasswordOptions? = null, private val plexEnabled: Boolean = usesPlex,
        private val oidc: Boolean? = null, private val legacy: Boolean = false) {
        val address get() = base.toString()
        val codeSupportsSso get() = oidc == true && PhoneMethod.Code in phoneMethods
        val phoneMethods get() = buildList {
            if (clientID != "otohari") return@buildList
            if (base.isHttps && !offersBrowser && !usesPlex) add(PhoneMethod.Code)
            if (offersBrowser && oidc == true) add(PhoneMethod.Browser)
            if (passwords != null) add(PhoneMethod.Password)
            if (plexEnabled) add(PhoneMethod.Plex)
            // Older servers do not advertise app registration. Retain browser SSO.
            if (offersBrowser && oidc != true && (legacy || oidc == null)) add(PhoneMethod.Browser)
        }
        // A separate user selection only. Never retry failed device approval with Plex.
        fun explicitPlex(): Pairing {
            if (!plexEnabled) throw unsupported()
            return Pairing(true)
        }

        suspend fun browser(name: String, open: suspend (String) -> String?): Session {
            if (!offersBrowser) throw unsupported()
            coroutineContext.ensureActive()
            val attempt = BrowserLogin(address, clientID, name)
            val started = clock()
            val reply = open(attempt.address) ?: throw LinkFailure("Browser sign-in was cancelled.")
            coroutineContext.ensureActive()
            if (clock() - started !in 0L..600_000L) throw LinkFailure("Sign-in expired. Start again.")
            val response = post("token", attempt.exchange(reply))
            coroutineContext.ensureActive()
            if (response.status != 200 || !response.type.substringBefore(';').trim().equals("application/json", true))
                throw LinkFailure("Couldn’t complete browser sign-in. Check the DN app registration and try again.")
            val token = deviceSessionToken(response.json())
            val verified = signInWithToken(token, name)
            if (clock() - started !in 0L..600_000L) throw LinkFailure("Sign-in expired. Start again.")
            return verified
        }

        suspend fun start(name: String, show: (Approval) -> Unit): Session {
            coroutineContext.ensureActive()
            if (!base.isHttps || offersBrowser && !usesPlex) throw unsupported()
            if (!usesPlex) return deviceLink(name, show)
            val token = plexLogin(address, clock, wait, show) { claim ->
                val path = if (claim == null) "auth/plex/start" else "auth/plex/poll/login"
                val body = claim?.toRequestBody("application/json".toMediaType()) ?: ByteArray(0).toRequestBody()
                signInRequest(Request.Builder().url(endpoint(path).build()).post(body).build(), 65_536)
            }
            return Session(token, name)
        }
    }

    private fun unsupported() = LinkFailure("Code unavailable. In DN, check Sign in with a code for $clientID (Device session) and the HTTPS public address under Security.")

    /** Public capability check only. Never issue a device code or start a browser session. */
    suspend fun codeSignInCheck(): CodeSignInCheck {
        if (!base.isHttps) throw unsupported()
        suspend fun offered(id: String): Boolean? {
            coroutineContext.ensureActive()
            val reply = providers(id)
            coroutineContext.ensureActive()
            if (reply.status != 200) throw LinkFailure("Couldn’t check sign-in options.")
            return when (val value = reply.json().opt("device_authorization")) {
                is Boolean -> value
                null -> null
                else -> throw LinkFailure("Unexpected sign-in options from DN.")
            }
        }
        return CodeSignInCheck(offered("otohari"), offered("otohari-tv"))
    }

    suspend fun pairing(allowBrowser: Boolean = false): Pairing {
        val response = providers()
        coroutineContext.ensureActive()
        if (response.status != 200) throw LinkFailure("Couldn’t check sign-in options.")
        val fields = response.json()
        val phone = allowBrowser && clientID == "otohari"
        val localDevice = clientID == "otohari" || clientID == "otohari-tv"
        val passwords = if (phone || (!base.isHttps && localDevice)) PasswordOptions(fields.opt("local") == true, fields.opt("jellyfin") == true)
            .takeIf { it.choices.isNotEmpty() } else null
        if (!base.isHttps) {
            if (!localDevice) throw unsupported()
            return Pairing(false, passwords = passwords)
        }
        return when (fields.opt("device_authorization")) {
            true -> Pairing(false, passwords = passwords, plexEnabled = phone && fields.opt("plex") == true,
                oidc = fields.opt("oidc") as? Boolean)
            false, null -> {
                val plex = fields.opt("plex")
                if (plex != null && plex != JSONObject.NULL && plex !is Boolean) throw unsupported()
                if (phone) Pairing(plex == true, offersBrowser = true, passwords = passwords,
                    oidc = fields.opt("oidc") as? Boolean, legacy = !fields.has("device_authorization"))
                else if (plex == true) Pairing(true) else throw unsupported()
            }
            else -> throw unsupported()
        }
    }

    /** Existing callers explicitly requesting device authorization never switch methods. */
    suspend fun link(name: String, show: (Approval) -> Unit): Session {
        val method = pairing()
        if (method.usesPlex) throw unsupported()
        return method.start(name, show)
    }

    private fun deviceSessionToken(body: JSONObject): String {
        val token = body.opt("access_token") as? String
        require(body.opt("credential_kind") == "device_session" && body.opt("token_type") == "Bearer" &&
            token != null && token.matches(Regex("[!-~]{1,8192}")))
        return token
    }

    private suspend fun deviceLink(name: String, show: (Approval) -> Unit): Session {
        val grant = post("device", mapOf("name" to name))
        if (grant.status != 200) throw LinkFailure("Check the app registration and HTTPS address in DN.")
        val data = grant.json()
        val code = data.getString("user_code")
        val secret = data.getString("device_code")
        val seconds = data.getLong("expires_in")
        var interval = data.optLong("interval", 5)
        require(seconds in 1..86400 && interval in 1..86400 && secret.matches(Regex("[!-~]{1,512}")))
        require(code.matches(Regex("[A-Z2-9]{3}-?[A-Z2-9]{3}")))
        val address = base.newBuilder().addPathSegments("connect/device").build().toString()
        require(data.getString("verification_uri") == address)
        val qr = data.optString("verification_uri_complete", address)
        require(qr == address || qr == "$address#code=$code")
        val deadline = clock() + seconds * 1000
        show(Approval(code, address, qr))
        while (clock() < deadline) {
            wait(minOf(interval * 1000, deadline - clock()).coerceAtLeast(0))
            coroutineContext.ensureActive()
            if (clock() >= deadline) break
            val reply = post("token", mapOf(
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code", "device_code" to secret
            ))
            if (clock() >= deadline) break
            if (reply.status == 429) { interval += 5; continue }
            val body = reply.json()
            if (reply.status == 200) {
                return Session(deviceSessionToken(body), name)
            }
            when (body.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                "access_denied" -> throw LinkFailure("Sign-in was declined.")
                "expired_token", "invalid_grant" -> break
                else -> throw LinkFailure("Couldn’t link this device. Please try again.")
            }
        }
        throw LinkFailure("The code expired. Request a new one.")
    }

    inner class Session internal constructor(private val token: String, private val device: String) {
        internal val routeController = ServerRouteController(
            remoteURL = base,
            clientID = clientID,
            token = token,
            remoteProxy = proxy,
            liveEvents = liveEvents,
            fetch = this@DroppedNeedle.request,
            now = clock
        )

        private fun endpoint(path: String) = routeController.activeBaseURL.newBuilder().addPathSegments("api/v3/$path")

        @Volatile var libraryAccess: LibraryAccess? = null
            private set
        // Older servers ignore unknown query fields on downloads/clear. Never probe support with a write.
        internal suspend fun supportsAlbumDismissal(): Boolean {
            val call = Request.Builder().url(routeController.activeBaseURL.newBuilder().addPathSegment("openapi.json").build())
                .header("Cache-Control", "no-cache").build()
            val prepared = routeController.prepareRequest(call, schemaProbe = true)
            val reply = routeExecute(prepared, 4_194_304, schemaProbe = true)
            if (reply.status != 200) return false
            return withContext(Dispatchers.Default) {
                val parameters = reply.json().optJSONObject("paths")?.optJSONObject("/api/v3/downloads/clear")
                    ?.optJSONObject("post")?.optJSONArray("parameters") ?: return@withContext false
                (0 until parameters.length()).any {
                    val param = parameters.optJSONObject(it)
                    param?.opt("in") == "query" && param.opt("name") == "release_group_mbid" &&
                        param.optJSONObject("schema")?.opt("type") == "string"
                }
            }
        }

        internal val observations = PickObservations()
        internal val sessionScope = Any()
        internal val jamOrigin get() = serverAddress.trimEnd('/')
        internal fun liveJamCall(): okhttp3.Call? {
            if (!liveEvents || offlineOnly) return null
            val request = authenticated(endpoint("events/stream").build()).newBuilder()
                .header("Accept", "text/event-stream").build()
            return jamEvents.newCall(request)
        }
        @Volatile var viewedMedia: ViewedMedia? = null

        internal suspend fun lyricReply(id: String, refresh: Boolean, cache: Boolean): Reply {
            val path = "library/tracks/" + identifier(id) + "/lyrics"
            suspend fun fetch(): Reply {
                val call = authenticated(endpoint(path).build())
                val reply = request(if (refresh) call.newBuilder().header("Cache-Control", "no-cache").build() else call, 8_388_608)
                // DN returns 404 for missing lyrics. Never replace a good copy with a broken refresh.
                if (refresh && reply.status == 200 && lyricLines(reply.json()).isEmpty()) throw java.io.IOException()
                return reply
            }
            // Recheck pre-word-timing responses once online, keeping the old offline fallback.
            return if (cache) viewed(ViewedKind.Lyrics, path, refresh, version = 1L) { fetch() } else fetch()
        }

        private val albumCovers = AlbumCoverVersions()
        fun coverVersion(albumId: String): Long? = albumCovers[albumId]

        @Volatile private var useLocalAlbumArtwork = false

        internal suspend fun image(path: String, cache: Boolean = true, refresh: Boolean = false, group: String? = null): Reply {
            val version = if (path.startsWith("covers/album/")) coverVersion(identifier(path.removePrefix("covers/album/"))) else null
            suspend fun readImage(route: String): Reply {
                val url = endpoint(route).addQueryParameter("size", "500")
                if (version != null && route == path) url.addQueryParameter("v", version.toString())
                val call = authenticated(url.build())
                return request(if (refresh) call.newBuilder().header("Cache-Control", "no-cache").build() else call, ViewedKind.Artwork.maxItem.toLong())
            }
            suspend fun fetch(): Reply {
                if (!path.startsWith("covers/album/")) return readImage(path)
                val local = "library/albums/" + identifier(path.removePrefix("covers/album/")) + "/artwork"
                // Prefer DN 3.5's selection. Only a known route error changes
                // the session preference, but any 404 can try the local file.
                var routeMissing = false
                if (!useLocalAlbumArtwork) {
                    val reply = readImage(path)
                    if (reply.status != 404) return reply
                    routeMissing = reply.bytes.isNotEmpty() &&
                        runCatching { reply.json().optJSONObject("error")?.optString("code") }.getOrNull() == "NOT_FOUND"
                }
                coroutineContext.ensureActive()
                val fallback = readImage(local)
                if (routeMissing && fallback.status == 200) useLocalAlbumArtwork = true
                if (fallback.status != 404 || group == null || !group.matches(mbid)) return fallback
                coroutineContext.ensureActive()
                return readImage("covers/release-group/$group")
            }
            // One key for all routes, including offline lookups.
            return if (cache) viewed(ViewedKind.Artwork, path, refresh, version) { fetch() } else fetch()
        }

        suspend fun cachedArtwork(albumId: String, artist: Pin?, tile: String?): ByteArray? {
            val cache = viewedMedia ?: return null
            suspend fun get(path: String) = cache.lookup(ViewedKind.Artwork, path)?.data
            if (tile != null) return CollectionArt.path(tile)?.let { get(it) }
            if (artist != null) {
                artist.seed?.artist?.takeIf { it.matches(mbid) }?.let { get("covers/artist/$it")?.let { data -> return data } }
                return get("library/artists/" + artist.id + "/artwork")
            }
            return get("covers/album/$albumId")
        }

        // Per sign-in, shared by browsing, history and the service. Keep request construction
        // available for Media3's file-backed queue. Block dispatch, including external previews.
        var offlineOnly: Boolean
            get() = routeController.offlineOnly
            set(value) { routeController.offlineOnly = value }
        val mayCheckRequests get() = !libraryOnly && !offlineOnly && clientID == "otohari"

        // A remembered phone can still have Wi-Fi when DN itself is unreachable.
        // Keep reads enabled so the first successful authenticated GET restores reporting.
        private val cachedProfile = MutableStateFlow(false)
        val usingCachedProfile = cachedProfile.asStateFlow()
        fun onProfileRestored(profile: ListenerProfile) {
            if (profile.offline && !offlineOnly) cachedProfile.value = true
        }

        suspend fun recheckCachedProfile() {
            if (cachedProfile.value && !offlineOnly) read("me")
        }

        private suspend fun routeExecute(call: Request, limit: Long, schemaProbe: Boolean = false): Reply {
            if (offlineOnly) throw java.net.ConnectException("Offline mode")
            val reply = routeController.execute(call, limit, schemaProbe)
            if (cachedProfile.value && !offlineOnly && call.method == "GET" &&
                call.header("Authorization") != null && reply.status == 200) cachedProfile.value = false
            return reply
        }

        private val request: suspend (Request, Long) -> Reply = { call, limit ->
            routeExecute(call, limit, schemaProbe = false)
        }

        fun requireStreaming() {
            if (offlineOnly) throw java.net.ConnectException("This song is not downloaded.")
        }
        internal val sessionsPage: String
            get() = base.newBuilder().addPathSegment("profile").fragment("sessions").build().toString()
        // This only discovers code sign-in. DN decides approval rights at review time.
        // Never send the phone token or proxy secrets to the browser or the other device.
        suspend fun deviceApprovalPage(): String? {
            if (!base.isHttps || offlineOnly) return null
            for (registration in listOf("otohari-tv", "otohari")) {
                if (offlineOnly) return null
                val reply = providers(registration)
                if (reply.status != 200) return null
                when (reply.json().opt("device_authorization")) {
                    true -> return base.newBuilder().addPathSegments("connect/device").build().toString()
                    false, null -> continue // A registration may omit the capability.
                    else -> return null
                }
            }
            return null
        }

        val serverQrAddress get() = ServerQr.address(serverAddress)

        fun webPage(pin: Pin): String? = when (pin.kind) {
            Kind.Album -> webDetail("library/albums", pin.id)
            Kind.CatalogAlbum -> webAlbum(pin.id)
            Kind.Artist -> webDetail("library/artists", pin.id)
            Kind.Playlist -> webDetail("playlists", pin.id)
            else -> null
        }

        fun webAlbum(group: String?): String? =
            group?.takeIf { it.lowercase().matches(mbid) }?.let { webDetail("album", it) }

        private fun webDetail(route: String, id: String): String? {
            if (offlineOnly || id.length > 256 || id.any { it.isISOControl() }) return null
            return runCatching {
                base.newBuilder().addPathSegments(route).addPathSegment(identifier(id)).build().toString()
            }.getOrNull()
        }
        val connectedAddress get() = serverAddress.trimEnd('/')
        val activeAddress: String get() = routeController.state.activeAddress
        val routeConfig: ServerRouteConfig get() = routeController.config
        val routeState: ServerRouteState get() = routeController.state
        val routeStateFlow: StateFlow<ServerRouteState> get() = routeController.stateFlow
        val hasProxyCredentials: Boolean get() = proxy != null
        val allowsLocalHttp: Boolean get() = isLocalHttpAllowed(clientID)

        fun configureRoute(config: ServerRouteConfig) {
            routeController.configure(config)
        }

        fun updateRouteNetwork(network: ServerRouteNetwork) {
            routeController.updateNetwork(network)
        }

        suspend fun testRouteConnection(): ServerRouteProbeResult = routeController.testConnection()

        internal fun replayHeaders(call: Request): Request = routeController.prepareReplayRequest(call)

        suspend fun serverVersion(): String {
            check(!offlineOnly)
            return read("version").getString("version").trim().also {
                require(it.length in 1..80 && it.none(Char::isISOControl))
            }
        }

        val webTools: List<Pair<String, String>>
            get() {
                if (offlineOnly) return emptyList()
                val profile = base.newBuilder().addPathSegment("profile").build()
                fun link(fragment: String) = profile.newBuilder().fragment(fragment).build().toString()
                return listOf(
                    "Account security and avatar" to accountPage,
                    "Connect apps" to link("connect-apps"),
                    "Connected services" to servicesPage,
                    "Custom CSS and saved styles" to link("appearance"),
                    "Profile and linked media accounts" to profile.toString(),
                    "Listening and scrobbling" to historyUploadPage,
                    "Spotify connection" to link("spotify"),
                    "Your libraries" to link("libraries")
                )
            }

        val accountPage: String
            get() = base.newBuilder().addPathSegment("profile").fragment("account").build().toString()
        val servicesPage: String
            get() = base.newBuilder().addPathSegment("profile").fragment("connected-services").build().toString()
        val scrobbleServersPage: String?
            get() = if (offlineOnly) null else base.newBuilder().addPathSegment("profile").fragment("my-scrobble-servers").build().toString()

        fun downloadSourcesPage(page: TransferPage): String? =
            if (libraryOnly || offlineOnly || !page.viewer.admin || page.sourceNotice == null) null
            else base.newBuilder().addPathSegment("settings").addQueryParameter("tab", "sources").build().toString()

        val historyUploadPage: String
            get() = base.newBuilder().addPathSegment("profile").fragment("scrobbling").build().toString()

        private fun authenticated(url: HttpUrl): Request {
            if (libraryOnly && acquisitionURL(url))
                throw IOException("Server music requests are unavailable in this distribution.")
            return routeController.prepareRequest(
                Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            )
        }

        fun saveToVault(store: (ByteArray) -> Unit) {
            val config = routeController.config
            val data = JSONObject().put("server", base.toString()).put("client", clientID)
                .put("localHttpAddress", if (!base.isHttps) base.toString() else null)
                .put("device", device).put("token", token).put("proxy", proxy?.vaultRecord())
                .apply { if (config != ServerRouteConfig()) put("route", config.toJson()) }
                .toString().toByteArray()
            try { store(data) } finally { data.fill(0) }
        }

        suspend fun revoke() {
            val logout = authenticated(endpoint("auth/logout").build()).newBuilder()
                .post(ByteArray(0).toRequestBody()).build()
            if (routeController.execute(logout, 65536, logout = true).status != 204) throw IOException()
        }

        internal suspend fun preference(path: String, body: JSONObject, track: String? = null, limit: Long = 65536): JSONObject {
            val url = endpoint(path)
            if (track != null) url.addPathSegment("track").addPathSegment(identifier(track))
            val bytes = body.toString().toRequestBody("application/json".toMediaType())
            val call = authenticated(url.build()).newBuilder()
            val reply = request((if (track == null) call.post(bytes) else call.put(bytes)).build(), limit)
            if (track != null && reply.status in 400..499 && reply.status !in listOf(401, 408, 425, 429))
                throw FeedbackRejected()
            if (reply.status != 200) throw IOException()
            return reply.json().also {
                if (track != null) {
                    require(it.getString("kind") == "track")
                    identifier(it.getString("item_id"))
                }
            }
        }

        suspend fun rating(track: Track): Int = ratings(listOf(track)).getValue(track.id)

        suspend fun ratings(tracks: List<Track>): Map<String, Int> {
            val result = mutableMapOf<String, Int>()
            for (batch in tracks.map { identifier(it.id) }.distinct().chunked(1000)) {
                val rows = preference("ratings/lookup", JSONObject().put("track_ids", org.json.JSONArray(batch))).getJSONObject("tracks")
                for (id in batch) result[id] = if (!rows.has(id)) 0 else (rows.get(id) as Int).also { require(it in 0..5) }
            }
            return result
        }

        suspend fun rate(track: Track, stars: Int): Int = rate(track.id, stars)
        private suspend fun rate(track: String, stars: Int): Int {
            require(stars in 0..5)
            val result = preference("ratings", JSONObject().put("rating", stars), track)
            return (result.get("rating") as Int).also { require(it in 0..5) }
        }

        // DN exposes the flag on local track pages. An absent match is unknown, never false.
        suspend fun favoriteStatus(track: Track): Boolean? = trackDetails(track, recoverMetadata = true)?.opt("favorite") as? Boolean

        internal suspend fun trackDetails(track: Track, constrainAlbum: Boolean = true, recoverMetadata: Boolean = false): JSONObject? {
            identifier(track.id)
            val params = mutableMapOf("limit" to "40")
            if (constrainAlbum && track.albumId.isNotBlank()) params["album_id"] = identifier(track.albumId)
            if (track.title.isNotBlank()) params["q"] = track.title.trim().take(96)
            if (params.size == 1) return null
            // A playlist may retain an imported title or a superseded album ID.
            // Relax one constraint at a time, but never guess by name or accept duplicates.
            val queries = if (recoverMetadata && params.size == 3)
                listOf(params, params - "q", params - "album_id") else listOf(params)
            // Shared playlist tracks can be playable outside the personal library.
            val scope = if (libraryAccess != null) mapOf("view" to AlbumView.Server.wire) else emptyMap()
            for (query in queries) {
                val rows = read("library/tracks", params = query + scope).getJSONArray("items")
                require(rows.length() <= 40)
                val matches = rows.objects().filter { it.opt("id") == track.id }
                if (matches.isNotEmpty()) return matches.singleOrNull()
            }
            return null
        }

        suspend fun favorite(track: Track, enabled: Boolean): Boolean = favorite(track.id, enabled)
        suspend fun sendEdit(edit: SongEdit): Boolean = try {
            when (edit.field) {
                FeedbackField.Rating -> rate(edit.id, edit.value) == edit.value
                FeedbackField.Favorite -> favorite(edit.id, edit.value == 1) == (edit.value == 1)
            }
        } catch (_: FeedbackRejected) { false }

        private suspend fun favorite(track: String, enabled: Boolean): Boolean =
            preference("favorites", JSONObject().put("favorited", enabled), track).get("favorited") as Boolean

        /** Called on the history worker. True only when it is safe to return the claim to disk. */
        fun retryOfflinePlay(body: String, permitted: () -> Boolean): Boolean =
            app.droppedneedle.mobile.retryOffline(
                { call -> offlineCalls.newCall(routeController.prepareReplayRequest(call)) },
                endpoint("scrobble/submit").build(), token, body
            ) { !offlineOnly && permitted() }

        /** True only for a confirmed addition to DN history. Never retry an ambiguous stop. */
        suspend fun report(event: Listen.Event): Boolean {
            val url = endpoint("playback/" + event.kind.endpoint).build()
            val payload = event.body.put("device", device).toString().toRequestBody("application/json".toMediaType())
            val reply = request(authenticated(url).newBuilder().post(payload).build(), 65536)
            if (reply.status !in 200..299) throw IOException("Playback report was not accepted.")
            if (event.kind != Listen.Kind.Stop) return false
            val result = try { reply.json() } catch (_: org.json.JSONException) { return false }
            return result.opt("accepted") == true && result.opt("scrobbled") == true
        }

        internal suspend fun sectionRegistry(homeLayout: Boolean = false): JSONObject? {
            val path = if (homeLayout) "me/layouts/home" else "me/section-prefs"
            val call = authenticated(endpoint(path).build()).newBuilder()
                .tag(SectionRegistryRequest::class.java, SectionRegistryRequest).build()
            return request(call, 524288).takeIf { it.status == 200 }?.json()
        }

        // Genre names such as Drum/Bass are labels, not DN object identifiers.
        internal suspend fun genreDocument(name: String, offset: Int): JSONObject {
            val url = endpoint("home/genre").addPathSegment(name)
                .addQueryParameter("limit", "24")
                .addQueryParameter("artist_offset", offset.toString())
                .addQueryParameter("album_offset", offset.toString())
            val response = request(authenticated(url.build()), 8_388_608)
            if (response.status != 200) throw IOException()
            return response.json()
        }

        internal suspend fun read(path: String, id: String? = null, params: Map<String, String> = emptyMap()): JSONObject {
            val url = endpoint(path)
            params.forEach { (k, v) -> url.addQueryParameter(k, v) }
            if (id != null) url.addPathSegment(identifier(id))
            val response = request(authenticated(url.build()), 8_388_608)
            if (response.status != 200) throw IOException()
            return response.json().also {
                if (path == "me") libraryAccess = LibraryAccess.from(it)
                albumCovers.observe(path, it)
            }
        }

        suspend fun exportPlaylist(pin: Pin, format: PlaylistFormat, prefix: String): PlaylistFile {
            require(pin.kind == Kind.Playlist && pin.id.none(Char::isISOControl))
            val url = endpoint("playlists").addPathSegment(identifier(pin.id)).addPathSegment("export")
                .addQueryParameter("format", format.extension)
            format.prefix(prefix).takeIf { it.isNotEmpty() }?.let { url.addQueryParameter("prefix", it) }
            val call = authenticated(url.build()).newBuilder().header("Accept", format.mime).build()
            return format.file(pin.title, request(call, PlaylistFile.MAX_BYTES.toLong()))
        }

        internal suspend fun writePlaylist(method: String, segments: List<String>, body: JSONObject? = null): JSONObject {
            val response = mutate(method, listOf("playlists") + segments, body)
            if (response.status == 409 || response.status == 412) throw PlaylistChanged()
            if (response.status !in 200..201) throw IOException()
            return response.json()
        }

        internal suspend fun mutate(method: String, segments: List<String>, body: JSONObject? = null,
                                    query: Map<String, String> = emptyMap()): Reply {
            val url = endpoint(identifier(segments.first()))
            segments.drop(1).forEach { url.addPathSegment(identifier(it)) }
            query.forEach { (key, value) -> url.addQueryParameter(key, value) }
            val payload = (body?.toString()?.toByteArray() ?: if (method == "POST") byteArrayOf() else null)?.let { bytes ->
                object : okhttp3.RequestBody() {
                    override fun isOneShot() = true
                    override fun contentType() = if (body == null) null else "application/json".toMediaType()
                    override fun contentLength() = bytes.size.toLong()
                    override fun writeTo(sink: okio.BufferedSink) { sink.write(bytes) }
                }
            }
            coroutineContext.ensureActive()
            return request(authenticated(url.build()).newBuilder().method(method, payload).build(), 8_388_608)
        }

        private fun homeKey(owner: String): String {
            require(owner.isNotBlank() && owner.none { it.isISOControl() || it == '\u2028' || it == '\u2029' })
            val bytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest("$base\u0000$owner".toByteArray())
            return "pins.v1." + bytes.joinToString("") { "%02x".format(it) }
        }

        // Reuse the authenticated Home identity for online handoff verification.
        private var verifiedHomeKey: String? = null
        fun hasVerifiedHomeKey(key: String) = verifiedHomeKey == key && !offlineOnly

        suspend fun homeKey(): String {
            verifiedHomeKey = null
            val user = read("me").get("id") as String
            val key = homeKey(user)
            verifiedHomeKey = key
            return key
        }

        suspend fun homeScope(): String = homeKey()

        suspend fun setLater(album: WeeklyAlbum, saved: Boolean) {
            require(if (saved) album.canSave else album.saved)
            val url = endpoint("discover/later").addPathSegment(checkedGroup(album)).build()
            val call = authenticated(url).newBuilder()
            if (saved) {
                val json = JSONObject().put("title", album.title).put("artist_name", album.artist)
                    .put("artist_mbid", album.artistId)
                call.put(json.toString().toRequestBody("application/json".toMediaType()))
            } else call.delete()
            coroutineContext.ensureActive()
            if (request(call.build(), 65536).status != 204) throw IOException()
        }

        suspend fun previewBytes(clip: PreviewClip): ByteArray {
            val source = when {
                clip.library != null -> {
                    require(clip.library.owner === sessionScope && !offlineOnly)
                    stream(clip.library.track)
                }
                clip.heldID != null -> {
                    require(clip.heldID > 0)
                    authenticated(endpoint("held/files/${clip.heldID}/audio").build())
                }
                else -> return clip.load(request)
            }
            val call = source.newBuilder()
                .header("Range", "bytes=0-2097151").header("Accept", "audio/*, application/octet-stream")
                .header("Cache-Control", "no-store").header("Accept-Encoding", "identity").build()
            val response = request(call, 2_097_152)
            val type = response.type.substringBefore(';').trim().lowercase()
            if (response.status != 206 || response.bytes.size !in 1..2_097_152 ||
                !(type.startsWith("audio/") || type in setOf("application/octet-stream", "application/flac", "application/ogg")))
                throw IOException()
            return response.bytes
        }

        suspend fun discover() = discoverRows(read("discover"), owner = sessionScope)
        suspend fun artwork(key: String): ByteArray? {
            val path = CollectionArt.path(key) ?: return null
            // The shared cover editor compares live bytes at the same URL before writing.
            val reply = if (key.startsWith("playlist:"))
                request(authenticated(endpoint(path).build()), PlaylistArtwork.MAX_BYTES.toLong())
            else coverImage(path, cache = true)
            return reply.bytes.takeIf { reply.status == 200 }
        }

        suspend fun playlistCards() = playlistPicks(read("playlists"))
        suspend fun playlists() = playlistRows(read("playlists"))

        internal suspend fun planRadio(plan: JSONObject): List<Track> {
            val payload = plan.toString().toRequestBody("application/json".toMediaType())
            val url = endpoint("discover/radio/plan").build()
            val response = request(authenticated(url).newBuilder().post(payload).build(), 1_048_576)
            if (response.status != 200) throw IOException()
            return radioTracks(response.json())
        }

        suspend fun autoplay(queue: List<Track>): List<Track> {
            val last = queue.lastOrNull() ?: return emptyList()
            var recent = queue.takeLast(25)
            if (radioPlan(recent) == null) {
                // Playlist rows may have only names. Never seed radio with another recording of the same name.
                val source = last.albumId.takeIf { it.isNotBlank() }?.let { Pin(Kind.Album, it, last.album) }
                    ?: last.artistId?.takeIf { it.isNotBlank() }?.let { Pin(Kind.Artist, it, last.artist) }
                val match = tracks(false, source = source, term = last.title, limit = 100).tracks.firstOrNull { it.id == last.id }
                    ?: return emptyList()
                recent = recent.dropLast(1) + match
            }
            coroutineContext.ensureActive()
            val plan = radioPlan(recent) ?: return emptyList()
            val history = queue.takeLast(500).dropLast(1) + recent.last()
            return newSongs(queue + recent.last(), planRadio(plan.withRadioHistory(history)))
        }

        internal suspend fun similar(id: String, limit: Int, allowMissing: Boolean = false, place: AlbumPlace? = null): List<Track> =
            soundMatches(id, limit, allowMissing, place).map { it.track }

        suspend fun soundSeeds(text: String): List<Track> {
            val term = text.trim()
            if (term.length < 2) return emptyList()
            return tracks(false, term = term, limit = 12).tracks.distinctBy { it.id }.take(12)
        }

        suspend fun soundMatches(id: String, limit: Int = 10, allowMissing: Boolean = false, place: AlbumPlace? = null): List<SoundMatch> {
            require(limit in 1..50)
            // Keep the 3.5 request for personal or unknown seeds. Only a known server
            // selection on an unrestricted account can widen the search.
            val url = endpoint("library/tracks/" + identifier(id) + "/similar")
                .addQueryParameter("limit", limit.toString()).apply {
                    if (place == AlbumPlace.Server && libraryAccess?.restricted == false) addQueryParameter("view", "server")
                }.build()
            val reply = request(authenticated(url), 1_048_576)
            if (reply.status == 404) {
                if (allowMissing) return emptyList()
                throw SoundUnavailable()
            }
            if (reply.status != 200) {
                if (reply.bytes.decodeToString().contains("SOUND_ANALYSIS_OFF")) throw SoundUnavailable(true)
                throw IOException()
            }
            return similarMatches(id, reply.json()).take(limit)
        }

        suspend fun openRadio(pin: Pin, excludeTrackIds: List<String> = emptyList()): List<Track> {
            val cleaned = excludeTrackIds.filter { it.isNotBlank() }
            if (cleaned.isNotEmpty()) {
                val fresh = planRadio(pin.radioRequest(cleaned))
                if (fresh.isNotEmpty()) return fresh
            }
            return planRadio(pin.radioRequest())
        }

        suspend fun open(pin: Pin, cursor: String? = null): TrackPage = when (pin.kind) {
            Kind.Radio -> TrackPage(openRadio(pin), null)
            Kind.Similar -> TrackPage(similar(pin.id, limit = 30), null)
            Kind.Smart -> TrackPage(resolveSmart(id = pin.id), null)
            Kind.CustomMix, Kind.LocalSmart -> error("Open through the signed-in Home layout")
            Kind.Mix -> {
                val current = discover().find { it.pin.key == pin.key }
                current?.dailyMixPage ?: TrackPage(emptyList(), null)
            }
            Kind.Track -> TrackPage(listOf(pin.track()), null)
            Kind.Playlist -> playablePlaylist(pin.id)
            else -> tracks(false, cursor, pin)
        }

        suspend fun tracks(favorites: Boolean, cursor: String? = null, source: Pin? = null, recent: Boolean = false, term: String = "", shuffle: Boolean = false, filter: TrackFilter = TrackFilter(),
                           contributor: String? = null, limit: Int = 40, includePlayStats: Boolean = false, account: AccountRules? = null,
                           serverOrder: ServerOrder? = null, view: AlbumView = AlbumView.Mine): TrackPage {
            require(limit in 1..100)
            // An unmapped source would fetch the entire library.
            require(source?.catalogOnly != true)
            val query = endpoint("library/tracks").addQueryParameter("limit", limit.toString())
            if (view != AlbumView.Mine) {
                require(source == null && !favorites && !recent && libraryAccess?.views()?.contains(view) == true)
                query.addQueryParameter("view", view.wire)
            }
            if (includePlayStats) query.addQueryParameter("include_play_stats", "true")
            when (source?.kind) {
                Kind.Album -> {
                    query.addQueryParameter("album_id", source.id)
                    if (libraryAccess?.restricted == false) query.addQueryParameter("view", "server")
                }
                Kind.Artist -> query.addQueryParameter("artist_id", source.id)
                Kind.Genre -> query.addQueryParameter("genre", source.id)
                else -> Unit
            }
            if (contributor != null) {
                require(source?.kind == Kind.Album)
                query.addQueryParameter("artist_id", identifier(contributor))
            }
            if (term.isNotEmpty()) query.addQueryParameter("q", term)
            when {
                serverOrder != null -> {
                    require(!shuffle && !recent && source == null && contributor == null)
                    query.addQueryParameter("sort", "server_plays").addQueryParameter("order", serverOrder.value)
                        .addQueryParameter("include_server_plays", "true")
                }
                shuffle -> query.addQueryParameter("sort", "random")
                source?.kind == Kind.Album -> query.addQueryParameter("sort", "album").addQueryParameter("order", "asc")
                recent -> query.addQueryParameter("sort", "date_added").addQueryParameter("order", "desc")
            }
            if (account != null) {
                require(!filter.active && !recent && source == null && contributor == null)
                query.addQueryParameter("rule_group", account.browseQuery(Destination.Tracks))
                if (!shuffle && serverOrder == null) query.addQueryParameter("sort", account.sort.key).addQueryParameter("order", account.order)
            }
            filter.parameters(!shuffle && !recent && source == null && serverOrder == null).forEach { (key, value) -> query.addQueryParameter(key, value) }
            if (favorites || filter.favorites) query.addQueryParameter("favorites", "true")
            cursor?.let { query.addQueryParameter("after", it) }
            val reply = request(authenticated(query.build()), 1_048_576)
            if (reply.status != 200) throw IOException()
            val page = reply.json()
            val items = page.getJSONArray("items")
            require(items.length() <= limit)
            val next = if (page.isNull("next")) null else page.getString("next")
            require(next == null || (next.length in 1..8192 && next != cursor))
            val access = libraryAccess
            if (view != AlbumView.Mine) require(access?.views()?.contains(view) == true)
            val approvals = linkedMapOf<String, Pick>()
            val tracks = items.objects().mapNotNull { row ->
                val place = row.place()
                if (source?.kind == Kind.Album && place != null && access?.direct(place) == false) return@mapNotNull null
                val song = row.libraryTrack().let {
                    if (source?.kind == Kind.Album || view != AlbumView.Mine) it.copy(membership = place) else it
                }
                if (view == AlbumView.Mine || access?.direct(place) == true) song
                else {
                    approvals[song.albumId] = Pick(Pin(Kind.Album, song.albumId, song.album,
                        row.libraryDetail(song.artist)), "Albums")
                    null
                }
            }
            val counts = serverOrder?.let { page.getJSONObject("server_plays") }
            val totals = if (counts == null) emptyMap() else tracks.associate { it.id to counts.serverTotal(it.id) }
            // A non-personal view can contain approval-only rows. They are not songs in the queue.
            val extent = if (next != null && view == AlbumView.Mine)
                QueueExtent.fromPage(items.length(), page.opt("total")) else null
            return TrackPage(tracks, next, serverPlays = totals, extent = extent).also {
                it.approvalAlbums = approvals.values.toList()
                if (includePlayStats) it.playStats = page.optJSONObject("play_stats")
            }
        }

        // Never use a server-supplied name or raw credential as part of a filesystem path.
        val offlineScope: String get() = java.security.MessageDigest.getInstance("SHA-256")
            .digest("offline.v1\u0000$base\u0000$clientID\u0000$token".toByteArray())
            .joinToString("") { "%02x".format(it) }

        suspend fun checkDownloadAccess() {
            requireStreaming()
            if (read("download/access").opt("allowed") != true) throw DownloadDenied()
            requireStreaming()
        }

        suspend fun downloadRequest(track: Track, quality: StreamQuality = StreamQuality()): Request {
            val id = identifier(track.id)
            checkDownloadAccess()
            val request = if (quality.codec == Codec.Original)
                authenticated(endpoint("download/local/track").addPathSegment(id).build())
            else stream(track, quality)
            return request.newBuilder().header("Accept-Encoding", "identity").build()
        }

        private val analyses = TrackAnalysisCache()

        suspend fun loudness(id: String): Loudness = audioAnalysis(id).loudness

        suspend fun audioAnalysis(id: String): TrackAnalysis {
            if (offlineOnly) throw java.net.ConnectException("Offline mode")
            val key = identifier(id)
            return analyses.read(key) {
                val url = endpoint("library/tracks").addPathSegment(key).addPathSegment("loudness").build()
                val reply = request(authenticated(url).newBuilder().tag(Loudness::class.java, Loudness()).build(), 4096)
                TrackAnalysis(if (reply.status == 200) reply.json() else JSONObject())
            }
        }

        suspend fun conversionState(): String = read("playback/conversion").getString("conversion")

        fun stream(track: Track, quality: StreamQuality = StreamQuality()): Request {
            val url = endpoint("stream/local").addPathSegment(identifier(track.id))
            if (quality.codec != Codec.Original) url.addQueryParameter("format", quality.codec.name.lowercase())
                .addQueryParameter("max_bitrate", quality.kbps.toString())
            return authenticated(url.build())
        }

        fun durationLookup(track: Track): Request? {
            val url = endpoint("library/tracks").addQueryParameter("limit", "100")
            when {
                track.title.isNotBlank() -> url.addQueryParameter("q", track.title.trim())
                track.albumId.isNotBlank() -> url.addQueryParameter("album_id", track.albumId)
                else -> return null
            }
            return authenticated(url.build())
        }

        suspend fun linkedPortrait(link: PortraitLink): ByteArray {
            val reply = request(link.request, ArtistPortrait.MAX_BYTES.toLong())
            require(reply.status == 200 && reply.bytes.size in 1..ArtistPortrait.MAX_BYTES)
            return reply.bytes
        }

        suspend fun artistImage(pin: Pin): ByteArray? {
            require(pin.kind == Kind.Artist)
            val id = identifier(pin.id)
            if (offlineOnly) return cachedArtwork("", pin, null)
            pin.seed?.artist?.takeIf { it.matches(mbid) }?.let { artist ->
                val image = image("covers/artist/$artist")
                if (image.status == 200 && image.bytes.isNotEmpty()) return image.bytes
                if (image.status != 404 && image.status != 202) return null
            }
            val reply = image("library/artists/$id/artwork")
            return reply.bytes.takeIf { reply.status == 200 }
        }

        suspend fun cover(track: Track, cache: Boolean = true, cacheOnly: Boolean = false): ByteArray? {
            val preferred = CollectionArt.songPath(track.playlistArt)
            val album = track.albumId.takeIf { it.isNotBlank() }?.let { "covers/album/" + identifier(it) }
            val paths = listOfNotNull(preferred, album).distinct()
            val alias = "track-artwork/" + identifier(track.id)
            if (offlineOnly || cacheOnly) {
                if (!cache) return null
                for (path in paths + alias) viewedMedia?.lookup(ViewedKind.Artwork, path)?.data?.let { return it }
                return null
            }
            for (path in paths) {
                val reply = coverImage(path, cache, if (path == album) track.seed?.album else null)
                if (reply.status != 404) return reply.bytes.takeIf { reply.status == 200 }
            }
            // Some imports have a provider ID or no album at all. Resolve only
            // when art is requested, never while reading or enqueueing a playlist.
            if (track.title.isBlank() || offlineOnly) return null
            suspend fun resolve(): Reply {
                val row = trackDetails(track, constrainAlbum = false)
                val tile = row?.let { CollectionArt.songKey(it.optString("cover_url")) }
                val local = row?.optionalID("album_id")?.let { "covers/album/$it" }
                for (path in listOfNotNull(CollectionArt.songPath(tile), local).distinct()) {
                    if (path in paths) continue
                    val reply = coverImage(path, cache = false, group = if (path == local) row?.seed()?.album else null)
                    if (reply.status != 404) return reply
                }
                return Reply(404, byteArrayOf())
            }
            val reply = if (cache) viewed(ViewedKind.Artwork, alias) { resolve() } else resolve()
            return reply.bytes.takeIf { reply.status == 200 }
        }

        private suspend fun coverImage(path: String, cache: Boolean, group: String? = null): Reply {
            val result = image(path, cache, group = group)
            // DN returns 202 while populating an uncached cover. A warm-up
            // response is neither image data nor a reason to search the library.
            if (result.status != 202 || offlineOnly) return result
            wait(1000L)
            return if (offlineOnly) result else image(path, cache, group = group)
        }

        suspend fun cover(albumId: String): ByteArray? = cover(albumId, cache = true)

        suspend fun cover(albumId: String, cache: Boolean, group: String? = null): ByteArray? {
            if (albumId.isEmpty()) return null
            val reply = coverImage("covers/album/" + identifier(albumId), cache, group)
            return reply.bytes.takeIf { reply.status == 200 }
        }
    }
}

internal fun identifier(id: String): String {
    require(id.isNotBlank() && id != "." && id != ".." && id.none { it in "/\\%" })
    return id
}
