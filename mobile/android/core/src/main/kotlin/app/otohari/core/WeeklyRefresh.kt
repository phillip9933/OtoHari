package app.otohari.core

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** One budget per pending weekly set. A hidden view cancels its wait and may resume it on return. */
class WeeklyRefresh {
    private val remaining = AtomicInteger(LIMIT)

    suspend fun settled(session: DroppedNeedle.Session, language: AppLanguage = AppLanguage.en,
                        wait: suspend (Long) -> Unit = { delay(it) }): WeeklyPage? {
        while (remaining.get() > 0 && !session.offlineOnly) {
            wait(INTERVAL_MS)
            currentCoroutineContext().ensureActive()
            if (session.offlineOnly || remaining.getAndDecrement() <= 0) return null
            val page = try {
                session.weekly(WeeklyTab.Week, language = language)
            } catch (e: CancellationException) { throw e }
              catch (e: SessionExpired) { throw e }
              catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                continue
            }
            currentCoroutineContext().ensureActive()
            if (session.offlineOnly) return null
            if (!page.updating) return page
        }
        return null
    }

    companion object {
        const val LIMIT = 12
        const val INTERVAL_MS = 15_000L
    }
}
