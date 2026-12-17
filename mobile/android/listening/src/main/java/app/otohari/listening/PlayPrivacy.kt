package app.otohari.listening

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

// Only the Play phone host supplies this reader. No network or listener session is required.
internal val LocalPlayPolicy = staticCompositionLocalOf<(() -> String)?> { null }
internal val serverRequestsAllowed: Boolean
    @Composable get() = LocalPlayPolicy.current == null

private const val policyUrl = "https://github.com/phillip9933/OtoHari/blob/main/mobile/PRIVACY-PLAY.md"

internal enum class PrivacyPage(val title: String, val anchor: String) {
    Policy("Privacy policy", ""),
    Deletion("Request account deletion", "#request-account-deletion")
}

@Composable
internal fun PlayPrivacyLinks() {
    val policy = LocalPlayPolicy.current ?: return
    var page by remember { mutableStateOf<PrivacyPage?>(null) }
    for (item in PrivacyPage.entries) {
        TextButton({ page = item }) { Text(item.title) }
    }
    page?.let { PrivacyDialog(policy, it) { page = null } }
}

@Composable
internal fun PrivacyDialog(read: () -> String, page: PrivacyPage, close: () -> Unit) {
    val paragraphs by produceState<List<String>?>(null, read, page) {
        value = withContext(Dispatchers.IO) {
            try {
                val parts = read().replace("\r\n", "\n").trim().split("\n\n")
                if (page == PrivacyPage.Policy) parts.filterNot { it.startsWith("# ") }
                else parts.dropWhile { it != "## " + page.title }.drop(1).takeWhile { !it.startsWith("## ") }
            } catch (_: IOException) { emptyList() }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(page.title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val copy = paragraphs
            when {
                copy == null -> LinearProgressIndicator()
                copy.isEmpty() -> Text("This copy is unavailable. Open the policy online.")
                else -> for (part in copy) {
                    if (part.startsWith("## ")) Heading(part.removePrefix("## "))
                    else Text(part.replace(Regex("""\[(.+?)]\([^)]+\)"""), "$1"),
                        Modifier.padding(bottom = 12.dp))
                }
            }
            WebDetail(policyUrl + page.anchor, if (page == PrivacyPage.Policy)
                "Read the privacy policy online" else "Open deletion instructions online")
        }
    }, confirmButton = { TextButton(close) { Text("Close") } })
}
