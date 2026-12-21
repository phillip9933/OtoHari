package app.otohari.core

import org.json.JSONObject

data class TileAppearance(
    val buttonColor: String? = null,
    val buttonIconColor: String? = null,
    val buttonOrientation: String? = null,
    val iconMode: String? = null,
    val labelName: String? = null,
    val labelPosition: String? = null,
    val showLabel: Boolean? = null,
    val faderOpacity: Int? = null,
    val textSize: String? = null,
    val vAlign: String? = null,
    val textOrientation: String? = null,
    val reserveLines: Boolean? = null,
    val buttonHaptics: String? = null,
    val controlColorMode: String? = null,
    val controlFaceColor: String? = null,
    val controlIndicatorColor: String? = null
) {
    fun valid(field: PlayerField): Boolean {
        if (!field.button && listOf(buttonColor, buttonIconColor, buttonOrientation, labelName, labelPosition, showLabel).any { it != null }) return false
        if (buttonColor != null && !color.matches(buttonColor) || buttonIconColor != null && !color.matches(buttonIconColor)) return false
        if (buttonOrientation != null && buttonOrientation !in listOf("horizontal", "vertical")) return false
        if (iconMode != null && (!field.button && !field.adjustable || iconMode !in listOf("fill", "fixed"))) return false
        if (labelPosition != null && labelPosition !in listOf("above", "below") || (labelName?.length ?: 0) > 64) return false
        if (faderOpacity != null && (!field.progress || faderOpacity !in 0..100)) return false
        if (textSize != null && (!field.metadata || textSize !in listOf("small", "normal", "large"))) return false
        if (textOrientation != null && (!field.metadata || textOrientation !in listOf("horizontal", "vertical"))) return false
        if (reserveLines != null && !field.metadata) return false
        if (buttonHaptics != null && ((!field.button && !field.adjustable && field != PlayerField.Artwork) ||
            buttonHaptics !in listOf("off", "soft", "firm"))) return false
        if (!field.adjustable && (controlColorMode != null || controlFaceColor != null || controlIndicatorColor != null)) return false
        if (controlColorMode != null && controlColorMode != "theme" && controlColorMode != "custom") return false
        if (controlFaceColor != null && !color.matches(controlFaceColor) ||
            controlIndicatorColor != null && !color.matches(controlIndicatorColor)) return false
        return vAlign == null || vAlign in listOf("start", "center", "end")
    }

    internal fun encode(row: JSONObject) {
        buttonColor?.let { row.put("buttonColor", it) }
        buttonIconColor?.let { row.put("buttonIconColor", it) }
        buttonOrientation?.let { row.put("buttonOrientation", it) }
        iconMode?.let { row.put("iconMode", it) }
        labelName?.let { row.put("labelName", it) }
        labelPosition?.let { row.put("labelPosition", it) }
        showLabel?.let { row.put("showLabel", it) }
        faderOpacity?.let { row.put("faderOpacity", it) }
        textSize?.let { row.put("textSize", it) }
        textOrientation?.let { row.put("textOrientation", it) }
        reserveLines?.let { row.put("reserveLines", it) }
        buttonHaptics?.let { row.put("buttonHaptics", it) }
        controlColorMode?.let { row.put("controlColorMode", it) }
        controlFaceColor?.let { row.put("controlFaceColor", it) }
        controlIndicatorColor?.let { row.put("controlIndicatorColor", it) }
        vAlign?.let { row.put("vAlign", it) }
    }

    companion object {
        internal val color = Regex("#[0-9A-Fa-f]{6}")
        internal val keys = setOf("buttonColor", "buttonIconColor", "buttonOrientation", "iconMode", "labelName", "labelPosition", "showLabel", "faderOpacity", "textSize", "vAlign",
            "textOrientation", "reserveLines", "buttonHaptics", "controlColorMode", "controlFaceColor", "controlIndicatorColor")
        internal fun decode(row: JSONObject) = TileAppearance(
            if (row.has("buttonColor")) row.get("buttonColor") as String else null,
            if (row.has("buttonIconColor")) row.get("buttonIconColor") as String else null,
            if (row.has("buttonOrientation")) row.get("buttonOrientation") as String else null,
            if (row.has("iconMode")) row.get("iconMode") as String else null,
            if (row.has("labelName")) row.get("labelName") as String else null,
            if (row.has("labelPosition")) row.get("labelPosition") as String else null,
            if (row.has("showLabel")) row.get("showLabel") as Boolean else null,
            if (row.has("faderOpacity")) row.get("faderOpacity") as Int else null,
            if (row.has("textSize")) row.get("textSize") as String else null,
            if (row.has("vAlign")) row.get("vAlign") as String else null,
            if (row.has("textOrientation")) row.get("textOrientation") as String else null,
            if (row.has("reserveLines")) row.get("reserveLines") as Boolean else null,
            if (row.has("buttonHaptics")) row.get("buttonHaptics") as String else null,
            if (row.has("controlColorMode")) row.get("controlColorMode") as String else null,
            if (row.has("controlFaceColor")) row.get("controlFaceColor") as String else null,
            if (row.has("controlIndicatorColor")) row.get("controlIndicatorColor") as String else null
        )
    }
}
