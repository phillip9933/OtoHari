package app.otohari.core

import org.json.JSONObject

/** Keep inactive design options when switching mechanisms in a shared player layout. */
data class GridArtwork(val style: String? = null, val cassette: String? = null, val cd: String? = null,
                       val orientation: String? = null, val spin: Boolean? = null, val rpm: Double? = null,
                       val mediaLabel: String? = null, val recordCoverage: String? = null,
                       val behind: Boolean? = null, val deckDesign: String? = null, val finish: String? = null,
                       // Per-target metadata. Never write these fields into a standalone layout.
                       val deckColor: String? = null, val tapeColor: String? = null,
                       val armDesign: String? = null) {
    fun compatibleColors() = copy(deckColor = deckColor.takeIf { hasTransport },
        tapeColor = tapeColor.takeIf { style == "cassette" })

    val valid get() = (deckColor == null || hasTransport && TileAppearance.color.matches(deckColor)) &&
        (tapeColor == null || style == "cassette" && TileAppearance.color.matches(tapeColor)) &&
        (finish == null || finish in listOf("theme", "graphite", "silver", "walnut", "ivory", "cobalt", "berry")) &&
        (style == null || style in listOf("cover", "turntable", "cassette", "cd")) &&
        (cassette == null || cassette in listOf("original", "portable", "deck")) &&
        (cd == null || cd == "clear" || cd == "portable") &&
        (orientation == null || orientation == "vertical" || orientation == "horizontal") &&
        (mediaLabel == null || mediaLabel == "artwork" || mediaLabel == "track") &&
        (recordCoverage == null || recordCoverage == "label" || recordCoverage == "full") &&
        (deckDesign == null || deckDesign in listOf("classic", "halo", "listening-room")) &&
        (armDesign == null || armDesign == "classic" || armDesign == "listening-room") &&
        (rpm == null || rpm in 5.0..45.0 || rpm == 180.0)

    val tint get() = when (finish) {
        "graphite" -> 0x414447
        "silver" -> 0xbebeb9
        "walnut" -> 0x87563b
        "ivory" -> 0xf4e5c7
        "cobalt" -> 0x4171a9
        "berry" -> 0xca267a
        else -> null
    }

    fun mode(finish: PlayerFinish?) = when (style) {
        "turntable" -> when (this.finish ?: finish?.key) {
            "walnut" -> Visualizer.Walnut
            "silver", "ivory" -> Visualizer.Ivory
            else -> Visualizer.Studio
        }
        "cassette" -> when (cassette) {
            "portable" -> Visualizer.Portable
            "deck" -> Visualizer.Deck
            else -> Visualizer.Tape
        }
        "cd" -> if (cd == "portable") Visualizer.PortableCD else Visualizer.ClearCD
        else -> Visualizer.None
    }

    // The library sets coverage and design explicitly. Keep older implicit
    // decks and the separate Studio 33 design on their original renderers.
    val classicWalnut get() = style == "turntable" && finish == "walnut" &&
        deckDesign == "classic" && recordCoverage != null
    val halo get() = style == "turntable" && deckDesign == "halo"
    val defaultKey: DeckKeyStyle? get() = if (behind != true) null else when (style) {
        "turntable" -> if (halo) DeckKeyStyle.Glass else DeckKeyStyle.Push
        "cassette" -> DeckKeyStyle.Keycap
        "cd" -> if (cd == "portable") DeckKeyStyle.Recessed else DeckKeyStyle.Deck
        else -> null
    }
    val hasTransport get() = style == "cd" || style == "cassette"
    val trackLabel get() = mediaLabel == "track"
    val fullRecord get() = recordCoverage == "full"
    val vertical get() = orientation == "vertical"
    val speed get() = if (spin == false) RecordSpeed.restore("off") else rpm?.let(RecordSpeed::layout)

    fun effectiveSpeed(device: RecordSpeed) =
        speed ?: if (spin == true && device.rpm == 0.0) RecordSpeed.normal else device

    internal fun encode(row: JSONObject) {
        finish?.let { row.put("artworkFinish", it) }
        behind?.let { row.put("artworkBehind", it) }
        armDesign?.let { row.put("armDesign", it) }
        deckDesign?.let { row.put("deckDesign", it) }
        style?.let { row.put("artworkStyle", it) }
        cd?.let { row.put("cdDesign", it) }
        cassette?.let { row.put("cassetteDesign", it) }
        orientation?.let { row.put("mediaOrientation", it) }
        mediaLabel?.let { row.put("mediaLabel", it) }
        recordCoverage?.let { row.put("recordCoverage", it) }
        spin?.let { row.put("spinArtwork", it) }
        rpm?.let { if (it == 180.0) row.put("recordSpeed", "ludicrous") else row.put("recordSpeed", it) }
    }

    companion object {
        internal val keys = setOf("artworkFinish", "artworkBehind", "deckDesign", "armDesign", "artworkStyle", "cassetteDesign", "cdDesign", "mediaOrientation", "spinArtwork", "recordSpeed", "mediaLabel", "recordCoverage")
        internal fun decode(row: JSONObject): GridArtwork {
            fun text(key: String) = if (row.has(key)) row.get(key) as String else null
            val speed = when (val value = row.opt("recordSpeed")) {
                null -> null
                "lp" -> RecordSpeed.normal.rpm
                "single" -> 45.0
                "ludicrous" -> 180.0
                else -> (value as Number).toDouble().also { require(it in 5.0..45.0) }
            }
            val style = text("artworkStyle")
            return GridArtwork(if (style == "record") "turntable" else style, text("cassetteDesign"), text("cdDesign"),
                text("mediaOrientation"), if (row.has("spinArtwork")) row.get("spinArtwork") as Boolean else null, speed,
                text("mediaLabel"), text("recordCoverage"),
                if (row.has("artworkBehind")) row.get("artworkBehind") as Boolean else null, text("deckDesign"), text("artworkFinish"),
                armDesign = text("armDesign"))
        }
    }
}
