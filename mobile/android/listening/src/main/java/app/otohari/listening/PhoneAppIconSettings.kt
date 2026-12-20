package app.otohari.listening

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon as AndroidIcon
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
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
import androidx.compose.ui.draw.rotate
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
        ShortcutIconEditor(selected)
    }
    Text(if (mode == IconMode.Follow) "Uses the closest color to your base theme when you leave OtoHari."
        else "The icon updates when you leave OtoHari.", color = muted, style = MaterialTheme.typography.bodySmall)
    if (PhoneLauncher.failed) Text("Couldn’t change the app icon. Try again.", color = MaterialTheme.colorScheme.error)
}

// Launcher aliases have to refer to packaged resources. A pinned shortcut can
// use a bitmap, and targets the activity so changing aliases never breaks it.
internal object HomeIcon {
    const val id = "otohari.custom.home"

    fun available(context: Context) = Build.VERSION.SDK_INT >= 26 &&
        context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

    fun render(context: Context, logo: Int, background: Int): Bitmap {
        val image = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(background or 0xff000000.toInt())
        val symbol = requireNotNull(context.getDrawable(R.drawable.oh_symbol)).mutate()
        symbol.setTint(logo or 0xff000000.toInt())
        // Center the mark in the adaptive icon safe zone.
        symbol.setBounds(106, 147, 326, 285)
        symbol.draw(canvas)
        return image
    }

    enum class Result { Requested, Updated, Unavailable }

    fun pin(context: Context, logo: Int, background: Int): Result {
        if (Build.VERSION.SDK_INT < 26) return Result.Unavailable
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return Result.Unavailable
        return try {
            val launch = Intent(Intent.ACTION_MAIN)
                .setClassName(context.packageName, context.packageName + ".MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val shortcut = ShortcutInfo.Builder(context, id).setShortLabel("OtoHari")
                .setIcon(AndroidIcon.createWithAdaptiveBitmap(render(context, logo, background)))
                .setIntent(launch).build()
            when {
                manager.pinnedShortcuts.any { it.id == id } ->
                    if (manager.updateShortcuts(listOf(shortcut))) Result.Updated else Result.Unavailable
                manager.requestPinShortcut(shortcut, null) -> Result.Requested
                else -> Result.Unavailable
            }
        } catch (_: RuntimeException) { Result.Unavailable }
    }
}

@Composable
private fun ShortcutIconEditor(initial: LauncherColor) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
        stateDescription = if (expanded) "Expanded" else "Collapsed"
    }.clickable(role = Role.Button) { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
        Text("Choose your own colors", Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleMedium)
        Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.rotate(if (expanded) 180f else 0f))
    }
    if (!expanded) return
    if (!HomeIcon.available(context)) {
        Text("This launcher doesn’t support custom Home screen shortcuts.", color = muted)
        return
    }
    val prefs = remember(context) { context.getSharedPreferences("launcher", Context.MODE_PRIVATE) }
    var logo by rememberSaveable { mutableIntStateOf(prefs.getInt("shortcut.logo", initial.ink)) }
    var paper by rememberSaveable { mutableIntStateOf(prefs.getInt("shortcut.paper", initial.paper)) }
    var editingLogo by rememberSaveable { mutableStateOf(true) }
    var result by remember { mutableStateOf<HomeIcon.Result?>(null) }
    Text("Create a Home screen shortcut. The app icon above stays selected.", color = muted,
        style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(Modifier.size(76.dp), shape = RoundedCornerShape(18.dp), color = rgb(paper)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.oh_symbol), null, Modifier.width(52.dp).height(33.dp), tint = rgb(logo))
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
            listOf("Logo", "Background").forEachIndexed { i, label ->
                SegmentedButton(selected = editingLogo == (i == 0), onClick = { editingLogo = i == 0 },
                    shape = SegmentedButtonDefaults.itemShape(i, 2), icon = {}, colors = phoneSegmentColors(),
                    modifier = Modifier.weight(if (i == 0) 1f else 1.6f)) { Text(label) }
            }
        }
    }
    val color = if (editingLogo) logo else paper
    for ((label, shift) in listOf("Red" to 16, "Green" to 8, "Blue" to 0)) {
        val channel = (color shr shift) and 255
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.widthIn(min = 60.dp))
            Slider(channel.toFloat(), onValueChange = { newValue ->
                val next = (color and (255 shl shift).inv()) or (newValue.roundToInt() shl shift)
                if (editingLogo) logo = next else paper = next
                result = null
            }, valueRange = 0f..255f, modifier = Modifier.weight(1f).ownHorizontalDrag().semantics {
                contentDescription = label
                stateDescription = channel.toString()
            }, onValueChangeFinished = {
                prefs.edit().putInt("shortcut.logo", logo).putInt("shortcut.paper", paper).apply()
            })
            Text(channel.toString(), Modifier.padding(start = 8.dp).widthIn(min = 34.dp))
        }
    }
    SecondaryButton(onClick = { result = HomeIcon.pin(context, logo, paper) }, enabled = logo != paper) {
        Text("Set Home screen shortcut")
    }
    when {
        logo == paper -> Text("Choose different colors for the logo and background.", color = muted)
        result == HomeIcon.Result.Updated -> Text("Shortcut updated.", color = muted)
        result == HomeIcon.Result.Unavailable -> Text("Couldn’t set the shortcut. Try again.", color = warning)
    }
}
