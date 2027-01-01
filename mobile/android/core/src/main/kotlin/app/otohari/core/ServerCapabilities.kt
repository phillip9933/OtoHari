package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

// Only for actions lacking a feature flag. Reading a positive capability from
// the relevant response is preferable, especially on development servers.
internal fun supports36Contract(version: String): Boolean {
    val parts = version.trim().removePrefix("v").substringBefore('+').split('.')
    return parts.size == 3 && parts[0] == "3" && (parts[1].toIntOrNull() ?: 0) >= 6 &&
        (parts[2].toIntOrNull() ?: -1) >= 0 && parts.all { it.all { digit -> digit in '0'..'9' } }
}

suspend fun DroppedNeedle.Session.supportsDN36(): Boolean {
    if (offlineOnly) return false
    return try {
        supports36Contract(serverVersion())
    } catch (error: CancellationException) {
        throw error
    } catch (error: SessionExpired) {
        throw error
    } catch (_: Exception) {
        coroutineContext.ensureActive()
        false
    }
}
