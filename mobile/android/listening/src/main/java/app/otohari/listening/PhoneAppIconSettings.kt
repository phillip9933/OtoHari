package app.otohari.listening

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

// The launcher, including after an upgrade, is the source of truth. Never disable MainActivity.
internal enum class LauncherColor(val ink: Int, val paper: Int) {
    Original(0xc8fb6c, 0x060807),
    Snow(0x151c21, 0xf4f4ee),
    Ocean(0x74deff, 0x05283f),
    Honey(0x332007, 0xffcd59),
    Coral(0x471b21, 0xff907e),
    Iris(0xcfbaff, 0x281740),
    Mint(0x023630, 0x78ebc6),
    Rose(0xffb8d7, 0x43142d);

    fun component(context: Context) = ComponentName(context.packageName, context.packageName + ".Launcher" + name)

    fun active(context: Context): Boolean = when (context.packageManager.getComponentEnabledSetting(component(context))) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> this == Original
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }

    fun applyTo(context: Context) {
        val manager = context.packageManager
        val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flags = PackageManager.DONT_KILL_APP
        val old = entries.filter { it != this && it.active(context) }
        if (Build.VERSION.SDK_INT >= 33) {
            manager.setComponentEnabledSettings((old + this).map {
                PackageManager.ComponentEnabledSetting(it.component(context), if (it == this) enable else disable, flags)
            })
        } else {
            // On older launchers ensure there is always at least one working entry.
            manager.setComponentEnabledSetting(component(context), enable, flags)
            old.forEach { manager.setComponentEnabledSetting(it.component(context), disable, flags) }
        }
    }
}

// Disabling the alias that launched the activity can close it, even with DONT_KILL_APP.
// Keep the selection across settings navigation and rotations, then switch when off screen.
internal object PhoneLauncher {
    var pending by mutableStateOf<LauncherColor?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun choose(color: LauncherColor) {
        pending = color
        failed = false
    }

    fun onStop(context: Context) {
        val color = pending ?: return
        failed = try {
            color.applyTo(context)
            false
        } catch (_: RuntimeException) { true }
        pending = null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneAppIconSettings() {
    val context = LocalContext.current
    val selected = PhoneLauncher.pending ?: LauncherColor.entries.singleOrNull { it.active(context) }
    PhoneSettingTitle("App icon")
    Text("Choose a color for this device. The icon updates when you leave OtoHari.", color = muted)
    FlowRow(Modifier.fillMaxWidth().selectableGroup().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (color in LauncherColor.entries) {
            val chosen = selected == color
            val shape = RoundedCornerShape(18.dp)
            Column(Modifier.width(86.dp).clip(shape).selectable(chosen, role = Role.RadioButton) {
                if (!chosen) PhoneLauncher.choose(color)
            }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(76.dp).border(if (chosen) 2.dp else 1.dp,
                    if (chosen) lime else MaterialTheme.colorScheme.outlineVariant, shape),
                    contentAlignment = Alignment.Center) {
                    Surface(Modifier.size(66.dp), shape = RoundedCornerShape(14.dp), color = rgb(color.paper)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.oh_symbol), null, Modifier.width(50.dp).height(32.dp), tint = rgb(color.ink))
                        }
                    }
                }
                Text(color.name, color = if (chosen) lime else lettering, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 5.dp))
            }
        }
    }
    if (PhoneLauncher.failed) Text("Couldn’t change the app icon. Try again.", color = MaterialTheme.colorScheme.error)
}
