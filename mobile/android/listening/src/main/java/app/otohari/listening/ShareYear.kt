package app.otohari.listening

import android.content.Intent
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import app.otohari.core.ListeningYear
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

@Composable
internal fun ShareYear(review: ListeningYear) {
    ShareImage("Share recap image") { yearCard(review) }
}

@Composable
internal fun ShareImage(title: String, create: () -> Bitmap) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Key(if (busy) "Preparing image…" else title) {
        if (!busy) {
            failed = false
            busy = true
            scope.launch {
                try {
                    val uri = withContext(Dispatchers.IO) {
                        val dir = File(context.cacheDir, "recap")
                        dir.mkdirs()
                        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }?.forEach { it.delete() }
                        val file = File(dir, UUID.randomUUID().toString() + ".png")
                        val image = create()
                        try { file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
                        finally { image.recycle() }
                        FileProvider.getUriForFile(context, context.packageName + ".recap", file)
                    }
                    val share = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(share, title))
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { failed = true }
                  finally { busy = false }
            }
        }
    }
    if (failed) Text("Couldn’t share this image.")
}

private fun yearCard(review: ListeningYear): Bitmap {
    val image = createBitmap(1080, 1440)
    val canvas = Canvas(image)
    val accent = Color.rgb(190, 240, 100)
    val muted = Color.rgb(196, 206, 194)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(0f, 0f, 920f, 1440f, Color.rgb(46, 63, 42), Color.rgb(8, 16, 12), Shader.TileMode.CLAMP)
    canvas.drawPaint(paint)
    paint.shader = null
    fun line(text: String, y: Int, size: Int, color: Int, bold: Boolean = false) {
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.color = color
        paint.textSize = size.toFloat()
        canvas.drawText(TextUtils.ellipsize(text, paint, 920f, TextUtils.TruncateAt.END).toString(), 80f, y.toFloat(), paint)
    }
    line("OTOHARI    /    YOUR YEAR", 126, 42, accent, true)
    line(review.summary.year.toString(), 345, 205, Color.WHITE, true)
    line("${review.summary.plays} plays" + if (review.summary.partial) " so far" else "", 470, 78, accent, true)
    line("${review.artists} artists   ·   ${review.days} listening days", 550, 48, muted)
    review.topSongs.take(5).forEachIndexed { i, song ->
        line("0${i+1}    ${song.title}", 700 + 142*i, 50, Color.WHITE, true)
        line(song.artist, 755 + 142*i, 40, muted)
    }
    return image
}
