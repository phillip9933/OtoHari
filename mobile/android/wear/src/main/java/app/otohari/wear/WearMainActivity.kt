package app.otohari.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.otohari.core.WearCommand

class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OtoHariWearTheme {
                WearApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WearClientRegistry.client.send(WearCommand.RequestSync)
    }
}
