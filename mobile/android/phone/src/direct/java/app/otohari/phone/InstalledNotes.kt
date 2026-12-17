package app.otohari.phone

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val NOTES_URL = "https://api.github.com/repos/phillip9933/OtoHari/releases/tags/"
private const val MAX_RESPONSE_BYTES = 512L * 1024
private const val CACHE_AGE_MS = 86_400_000L
private val versionPattern = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")
private val unsafeControls = Regex("""[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]""")

// Never reuse the listener's authenticated DroppedNeedle client or follow a moved release.
internal val installedNotesHttp by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
}

internal fun plainNotes(value: String): String {
    val text = value.replace(unsafeControls, "").trim().take(8000)
    return if (text.lastOrNull()?.isHighSurrogate() == true) text.dropLast(1) else text
}

private fun Response.releaseText(tag: String): String? {
    if (code == 404) return null
    check(code == 200)
    val payload = checkNotNull(body)
    check(payload.contentLength() <= MAX_RESPONSE_BYTES)
    // Check the decoded stream too, including chunked and transparently decompressed responses.
    val source = payload.source()
    check(!source.request(MAX_RESPONSE_BYTES + 1))
    val release = JSONObject(source.readUtf8())
    check(release.get("tag_name") == tag && (!release.has("draft") || release.get("draft") == false))
    val notes = release.get("body")
    return if (notes === JSONObject.NULL) "" else plainNotes(notes as String)
}

internal data class InstalledNotesResult(val text: String?, val refreshFailed: Boolean = false)

internal class InstalledNotesSource(
    private val read: () -> String?,
    private val save: (String) -> Unit,
    private val http: OkHttpClient = installedNotesHttp,
) {
    // Keep just one tagged entry, so upgrades cannot display another version's notes.
    suspend fun load(version: String, now: Long = System.currentTimeMillis()): InstalledNotesResult = withContext(Dispatchers.IO) {
        if (version.length > 80 || !versionPattern.matches(version)) return@withContext InstalledNotesResult("")
        val tag = "android-v$version"
        val cached = try {
            read()?.let { JSONObject(it) }?.takeIf { it.get("tag") == tag }?.let {
                plainNotes(it.get("notes") as String) to (it.get("time") as Number).toLong()
            }
        } catch (_: Exception) { null }
        if (cached != null && cached.second in (now - CACHE_AGE_MS + 1)..now) {
            return@withContext InstalledNotesResult(cached.first)
        }

        val text = try {
            val call = http.newCall(Request.Builder().url(NOTES_URL + tag).build())
            suspendCancellableCoroutine<String?> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                continuation.resumeWith(runCatching { call.execute().use { it.releaseText(tag) } })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext InstalledNotesResult(cached?.first, refreshFailed = true)
        } ?: return@withContext InstalledNotesResult("") // A missing release may be published later.

        try {
            save(JSONObject().put("tag", tag).put("time", now).put("notes", text).toString())
        } catch (_: Exception) {
            // A storage failure should still allow reading the fetched release.
        }
        InstalledNotesResult(text)
    }
}

@Composable
internal fun InstalledNotes(version: String) {
    val context = LocalContext.current.applicationContext
    var open by remember(version) { mutableStateOf(false) }
    var attempt by remember(version) { mutableIntStateOf(0) }
    Column {
        TextButton(onClick = { open = !open }, modifier = Modifier.semantics {
            stateDescription = if (open) "Expanded" else "Collapsed"
        }) {
            Text(if (open) "Hide release notes for $version" else "Release notes for installed version $version")
        }
        if (open) key(version, attempt) {
            val result by produceState<InstalledNotesResult?>(null) {
                val cache by lazy { context.getSharedPreferences("installed_release_notes", Context.MODE_PRIVATE) }
                value = InstalledNotesSource(
                    read = { cache.getString("release", null) },
                    save = { notes -> cache.edit { putString("release", notes) } },
                ).load(version)
            }
            val current = result
            val status = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            if (current == null) {
                Text("Loading release notes…", status)
            } else {
                // Literal text only. Markdown images, HTML and links never open external resources.
                current.text?.let {
                    Text(it.ifBlank { "No release notes were published for this version." },
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (current.refreshFailed) {
                    Text(if (current.text == null) "Could not load release notes."
                        else "Could not refresh release notes. Showing the saved copy.", status)
                    TextButton(onClick = { attempt++ }) { Text("Try again") }
                }
            }
        }
    }
}
