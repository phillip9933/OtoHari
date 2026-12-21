package app.otohari.listening

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.otohari.core.AppLanguage
import app.otohari.core.InterfaceLabel

internal fun AppLanguage.trackCount(count: Int): String =
    if (count == 1) this[InterfaceLabel.QueueOneTrack]
    else this[InterfaceLabel.QueueManyTracks].replace("{n}", count.toString())

internal data class InterfaceLanguage(val active: AppLanguage, val choice: AppLanguage?,
                                      val choose: (AppLanguage?) -> Unit)

internal val LocalLanguage = compositionLocalOf { InterfaceLanguage(AppLanguage.en, null) {} }

/** Keep OS app language authoritative on Android 13+, including changes outside Settings. */
@Composable
internal fun rememberLanguage(): InterfaceLanguage {
    val context = LocalContext.current
    val locales = LocalConfiguration.current.locales
    val system = remember(locales) { AppLanguage.resolve(locales.toLanguageTags().split(',')) }
    if (Build.VERSION.SDK_INT >= 33) {
        val manager = context.getSystemService(LocaleManager::class.java)
        if (manager != null) {
            val current = manager.applicationLocales.toLanguageTags().substringBefore(',')
            var choice by remember(current, locales) {
                mutableStateOf(AppLanguage.entries.find { it.name == current.substringBefore('-') })
            }
            return InterfaceLanguage(choice ?: system, choice) { language ->
                manager.applicationLocales = LocaleList.forLanguageTags(language?.name.orEmpty())
                choice = language
            }
        }
    }
    val prefs = remember(context) { context.getSharedPreferences("install", Context.MODE_PRIVATE) }
    var choice by remember(prefs) {
        mutableStateOf(AppLanguage.entries.find { it.name == prefs.getString("language", null) })
    }
    return InterfaceLanguage(choice ?: system, choice) {
        prefs.edit().putString("language", it?.name).apply()
        choice = it
    }
}
