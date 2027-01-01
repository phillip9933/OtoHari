package app.otohari.listening

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import app.otohari.core.Pin
import app.otohari.core.RequestLane
import app.otohari.core.PlaylistLink
import app.otohari.core.SongLink

/** The shortcut is a navigation request. No action carries a URL or starts playback. */
internal class PlaylistLaunch {
    var pending by mutableStateOf<String?>(null)
        private set

    // Never hold the original caption, read streams or resolve a link on receipt.
    var sharedSong by mutableStateOf<String?>(null)
        private set

    var downloads by mutableStateOf(false)
        private set

    var requestLane by mutableStateOf<RequestLane?>(null)
        private set

    fun dismissSong() { sharedSong = null }

    fun receive(context: Context, intent: Intent?): Boolean {
        if (intent == null || intent.data != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
        if (RequestAlerts.preview) RequestAlerts.requested(context, intent)?.let {
            dismiss()
            dismissSong()
            requestLane = it
            return true
        }
        if (DownloadAlerts.requested(context, intent)) {
            requestLane = null
            dismissSong()
            pending = null
            downloads = true
            return true
        }
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = runCatching { intent.getStringExtra(Intent.EXTRA_TEXT) }.getOrNull() ?: return false
            dismiss()
            sharedSong = SongLink.extract(text).orEmpty()
            return true
        }
        if (intent.action != action(context)) return false
        val handle = runCatching { intent.getStringExtra(EXTRA) }.getOrNull()
        if (!PlaylistLink.validToken(handle)) return false
        dismissSong()
        downloads = false
        requestLane = null
        pending = handle
        return true
    }

    fun restore(token: String?, openDownloads: Boolean = false, shared: String? = null) {
        pending = token?.takeIf { PlaylistLink.validToken(it) }
        downloads = pending == null && openDownloads
        sharedSong = if (pending == null && !downloads) shared?.let { SongLink.extract(it).orEmpty() } else null
    }
    fun dismiss() { pending = null; downloads = false; requestLane = null }

    fun take(context: Context, owner: String): Pin? {
        val token = pending ?: return null
        dismiss()
        val prefs = store(context, owner)
        return PlaylistLink.resolve(token) { prefs.getString(it, null) }
    }

    companion object {
        const val EXTRA = "otohari.playlist.handle"
        private fun action(context: Context) = context.packageName + ".OPEN_PLAYLIST"
        private fun store(context: Context, owner: String) =
            context.getSharedPreferences("playlist-links.$owner", Context.MODE_PRIVATE)

        fun available(context: Context) = Build.VERSION.SDK_INT >= 26 &&
            context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

        fun request(context: Context, owner: String, pin: Pin): Boolean {
            if (Build.VERSION.SDK_INT < 26 || !available(context)) return false
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
            // A playlist shortcut must outlive the currently enabled launcher color.
            val intent = Intent().setClassName(context.packageName, context.packageName + ".MainActivity")
            val prefs = store(context, owner)
            val old = prefs.getString(pin.key, null)
            val link = if (old == null) PlaylistLink.create(pin) else PlaylistLink.create(pin, old)
            link ?: return false
            intent.action = action(context)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            intent.putExtra(EXTRA, link.token)
            val shortcut = ShortcutInfo.Builder(context, link.token)
                .setShortLabel(link.pin.title).setIcon(Icon.createWithResource(context, context.applicationInfo.icon))
                .setIntent(intent).build()
            if (!manager.requestPinShortcut(shortcut, null)) return false
            prefs.edit { putString(pin.key, link.token); putString(link.token, link.encode()) }
            return true
        }

        fun reconcile(context: Context, owner: String, pin: Pin, deleted: Boolean) {
            if (Build.VERSION.SDK_INT < 26) return
            if (deleted) { remove(context, owner, pin); return }
            val prefs = store(context, owner)
            val token = prefs.getString(pin.key, null) ?: return
            val link = PlaylistLink.create(pin, token) ?: return
            prefs.edit { putString(token, link.encode()) }
            runCatching {
                val updated = ShortcutInfo.Builder(context, token).setShortLabel(link.pin.title).build()
                context.getSystemService(ShortcutManager::class.java)?.updateShortcuts(listOf(updated))
            }
        }

        fun remove(context: Context, owner: String, pin: Pin? = null) {
            if (Build.VERSION.SDK_INT < 26) return
            val prefs = store(context, owner)
            val tokens = if (pin == null) prefs.all.keys.filter { PlaylistLink.validToken(it) }
                else listOfNotNull(prefs.getString(pin.key, null))
            prefs.edit {
                if (pin == null) clear() else { remove(pin.key); tokens.forEach { remove(it) } }
            }
            if (tokens.isNotEmpty()) runCatching {
                context.getSystemService(ShortcutManager::class.java)?.disableShortcuts(tokens)
            }
        }
    }
}

@Composable
internal fun PlaylistShortcutButton(owner: String, pin: Pin, menu: Boolean = false) {
    val context = LocalContext.current
    if (remember(context) { runCatching { PlaylistLaunch.available(context) }.getOrDefault(false) } &&
        remember(pin) { PlaylistLink.create(pin) != null }) {
        var failed by remember(pin) { mutableStateOf(false) }
        val request = {
            failed = !runCatching { PlaylistLaunch.request(context, owner, pin) }.getOrDefault(false)
        }
        if (menu) MenuAction(false, R.drawable.oh_smartphone, "Add launcher shortcut", click = request)
        else Key("Add launcher shortcut", click = request)
        if (failed) androidx.compose.material3.Text("Couldn’t add a shortcut.", color = muted)
    }
}
