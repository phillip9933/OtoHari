package app.otohari.listening

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun WebDetail(url: String?, label: String, television: Boolean = false,
                       dropdown: Boolean = false, close: () -> Unit = {}) {
    if (url == null) return
    if (television) {
        var visible by remember(url) { mutableStateOf(false) }
        Key("Open on phone") { visible = true }
        if (visible) {
            val focus = remember { FocusRequester() }
            AlertDialog(onDismissRequest = { visible = false }, title = { Text(label) },
                text = {
                    Column {
                        remember(url) { linkQR(url) }?.let {
                            Image(it, "Scan to open on phone", Modifier.size(210.dp))
                        }
                        Text(url)
                    }
                }, confirmButton = {
                    TextButton({ visible = false }, Modifier.focusRequester(focus)) { Text("Close") }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                })
        }
        return
    }
    val context = LocalContext.current
    fun open() {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            context.startActivity(intent)
        } catch (error: RuntimeException) {
            if (error !is ActivityNotFoundException && error !is SecurityException) throw error
            Toast.makeText(context, "Couldn’t open the web app", Toast.LENGTH_SHORT).show()
            return
        }
        close()
    }
    if (dropdown) DropdownMenuItem(text = { Text(label) }, onClick = ::open,
        leadingIcon = { Icon(painterResource(R.drawable.oh_external_link), null) })
    else MenuAction(false, R.drawable.oh_external_link, label, click = ::open)
}
