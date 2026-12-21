package app.otohari.listening

import android.content.ContentResolver
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

@Composable
internal fun NspButton(session: DroppedNeedle.Session, expired: () -> Unit, edit: (NspImport) -> Unit) {
    var open by remember(session) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) {
        Icon(painterResource(R.drawable.oh_upload), null, Modifier.size(18.dp))
        Text("Import Navidrome playlist", Modifier.padding(start = 6.dp))
    }
    if (!open) return
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<NspImport?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !working) {
            working = true
            message = null
            report = null
            scope.launch {
                try {
                    val preview = withContext(Dispatchers.IO) {
                        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                        val field = OpenableColumns.DISPLAY_NAME
                        val name = resolver.query(uri, arrayOf(field), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(field)) else null
                        }
                        session.previewNsp(requireNotNull(name)) { requireNotNull(resolver.openInputStream(uri)) }
                    }
                    report = preview
                    if (preview == null) message = "This DN server doesn’t support Navidrome import."
                } catch (e: CancellationException) { throw e }
                  catch (_: SessionExpired) { expired() }
                  catch (_: Exception) { message = "Couldn’t preview this file. Check your connection and choose a valid .nsp file." }
                finally { working = false }
            }
        }
    }
    val result = report
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Import Navidrome playlist") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text("Choosing a .nsp file sends it to your DN server for review. Maximum 64 KiB. Nothing is saved until you save the playlist.") }
                if (working) item { LinearProgressIndicator() }
                message?.let { item { Text(it) } }
                if (result != null) {
                    if (result.title.isNotBlank()) item { Text(result.title, style = MaterialTheme.typography.titleMedium) }
                    item { Text(result.summary) }
                    items(result.notes) { Text(it) }
                }
            }
        }, dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        confirmButton = {
            if (result?.rules != null) TextButton(onClick = { open = false; edit(result) }) { Text("Review draft") }
            else TextButton(enabled = !working, onClick = {
                try { picker.launch(arrayOf("*/*")) }
                catch (_: android.content.ActivityNotFoundException) { message = "No file picker available." }
            }) { Text("Choose file") }
        })
}
