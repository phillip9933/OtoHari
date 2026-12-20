package app.otohari.listening

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.otohari.core.Palette
import androidx.compose.ui.text.font.FontWeight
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

    companion object {
        // Match the vivid part of each packaged icon against the base theme.
        fun match(palette: Palette): LauncherColor {
            if (!palette.dark) return Snow
            return entries.filterNot { it == Snow }.minBy { icon ->
                val tint = maxOf(icon.paper, icon.ink)
                listOf(16, 8, 0).sumOf { shift ->
                    val delta = ((tint shr shift) and 255) - ((palette.accent shr shift) and 255)
                    delta * delta
                }
            }
        }
    }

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
internal enum class IconMode(val label: String) { Default("Default"), Follow("Follow theme"), Custom("Custom") }

internal object PhoneLauncher {
    private fun prefs(context: Context) = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    private fun active(context: Context) = LauncherColor.entries.singleOrNull { it.active(context) }
    fun custom(context: Context): LauncherColor {
        val saved = prefs(context).getString("custom", null)
        return LauncherColor.entries.find { it.name == saved } ?: active(context) ?: LauncherColor.Original
    }

    fun mode(context: Context): IconMode {
        val saved = prefs(context).getString("mode", null)
        return IconMode.entries.find { it.name == saved }
            ?: if (custom(context) == LauncherColor.Original) IconMode.Default else IconMode.Custom
    }

    fun set(context: Context, mode: IconMode, custom: LauncherColor, palette: Palette) {
        prefs(context).edit().putString("mode", mode.name).putString("custom", custom.name).apply()
        sync(context, palette)
    }

    fun sync(context: Context, palette: Palette) {
        val target = when (mode(context)) {
            IconMode.Default -> LauncherColor.Original
            IconMode.Follow -> LauncherColor.match(palette)
            IconMode.Custom -> custom(context)
        }
        pending = target.takeUnless { it == active(context) }
        failed = false
    }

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
internal fun PhoneAppIconSettings(palette: Palette) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(PhoneLauncher.mode(context)) }
    var selected by remember { mutableStateOf(PhoneLauncher.custom(context)) }
    Text("App icon", color = lettering, fontWeight = FontWeight.SemiBold)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        IconMode.entries.forEachIndexed { index, option ->
            SegmentedButton(selected = mode == option, colors = phoneSegmentColors(), icon = {},
                shape = SegmentedButtonDefaults.itemShape(index, IconMode.entries.size),
                modifier = Modifier.weight(if (option == IconMode.Follow) 1.5f else 1f),
                onClick = {
                    mode = option
                    PhoneLauncher.set(context, mode, selected, palette)
                }) { Text(option.label, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
    }
    if (mode == IconMode.Custom) {
        FlowRow(Modifier.fillMaxWidth().selectableGroup().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (color in LauncherColor.entries) {
                val chosen = selected == color
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.width(86.dp).clip(shape).selectable(chosen, role = Role.RadioButton) {
                    selected = color
                    PhoneLauncher.set(context, mode, color, palette)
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
    }
    Text(if (mode == IconMode.Follow) "Uses the closest color to your base theme when you leave OtoHari."
        else "The icon updates when you leave OtoHari.", color = muted, style = MaterialTheme.typography.bodySmall)
    if (PhoneLauncher.failed) Text("Couldn’t change the app icon. Try again.", color = MaterialTheme.colorScheme.error)
}
