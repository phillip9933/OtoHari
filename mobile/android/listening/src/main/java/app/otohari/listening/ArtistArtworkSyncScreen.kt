package app.otohari.listening

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import app.otohari.core.AppLanguage
import app.otohari.core.ArtworkSyncFailure
import app.otohari.core.DroppedNeedle
import app.otohari.core.SessionExpired
import app.otohari.core.ViewedMedia
import app.otohari.core.syncArtistArtwork
import kotlinx.coroutines.*

@Composable
internal fun ArtistArtworkSync(
    session: DroppedNeedle.Session,
    cache: ViewedMedia,
    expired: (() -> Unit)? = null,
    onFinish: () -> Unit
) {
    key(session, cache) {
        val scope = rememberCoroutineScope()
        val finish by rememberUpdatedState(onFinish)
        val signIn by rememberUpdatedState(expired)
        var operation by remember { mutableStateOf<Job?>(null) }
        var status by remember { mutableStateOf("") }
        val japanese = LocalLanguage.current.active == AppLanguage.ja
        fun tr(en: String, ja: String) = if (japanese) ja else en

        TextButton(onClick = {
            val active = operation
            if (active != null) {
                active.cancel()
                return@TextButton
            }
            val task = scope.launch(start = CoroutineStart.LAZY) {
                status = tr("Loading artists…", "アーティストを読み込み中…")
                try {
                    val result = session.syncArtistArtwork(cache) {
                        status = tr("Checking artists: ", "アーティストを確認中: ") + "${it.checked} / ${it.total}"
                    }
                    status = tr("Checked ${result.checked} artists. Updated ${result.updated} images.",
                        "${result.checked} 件のアーティストを確認し、${result.updated} 枚の画像を更新しました。")
                } catch (cancelled: CancellationException) {
                    status = tr("Sync stopped.", "同期を停止しました。")
                    throw cancelled
                } catch (_: SessionExpired) {
                    if (isActive && session.viewedMedia === cache) signIn?.invoke()
                    status = tr("Sign in again to sync artwork.", "再度サインインしてアートワークを同期してください。")
                } catch (error: ArtworkSyncFailure) {
                    status = when (error.reason) {
                        ArtworkSyncFailure.Reason.Offline -> tr("Connect to DN and turn off offline mode to sync artwork.", "DN に接続してオフラインモードを解除してください。")
                        ArtworkSyncFailure.Reason.Disabled -> tr("Choose an artwork cache limit first.", "先にアートワークのキャッシュ上限を選択してください。")
                        ArtworkSyncFailure.Reason.Changed -> tr("Cache settings changed. Sync stopped.", "キャッシュ設定の変更により同期を停止しました。")
                        ArtworkSyncFailure.Reason.RepeatedPage -> tr("DN repeated an artwork page.", "DN から同じページが返されました。")
                        ArtworkSyncFailure.Reason.Running -> tr("Artwork sync is already running.", "アートワークを同期中です。")
                    }
                } catch (_: Exception) {
                    status = tr("Could not sync artwork.", "アートワークを同期できませんでした。")
                } finally {
                    operation = null
                    if (scope.isActive && session.viewedMedia === cache) finish()
                }
            }
            operation = task
            task.start()
        }) {
            Text(if (operation == null) tr("Sync artist artwork", "アーティスト画像を同期")
                else tr("Stop artwork sync", "アートワークの同期を停止"))
        }
        if (status.isNotEmpty()) Text(status, color = muted)
    }
}
