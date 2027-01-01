package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

enum class PlayerField(val key: String, val title: String) {
    Artwork("artwork", "Artwork"), Title("title", "Track title"), Artist("artist", "Artist"),
    Album("album", "Album"), Text("text", "Custom text"), Heading("heading", "Player heading"),
    Timeline("timeline", "Playback position"), Elapsed("elapsed", "Elapsed time"),
    Duration("duration", "Duration"), Remaining("remaining", "Remaining time"),
    Previous("previous", "Previous"), Toggle("toggle", "Play or pause"), Next("next", "Next"),
    Shuffle("shuffle", "Shuffle"), Repeat("repeat", "Repeat"), Lyrics("lyrics", "Lyrics"),
    Rating("rating", "Rate & favorite"), More("more", "More"), Queue("queue", "Queue"),
    Close("close", "Close player"), Favorite("favorite", "Favorite"), Output("output", "Audio output"),
    Playlist("playlist", "Add to playlist"), Quality("quality", "Audio quality"), Sleep("sleep", "Sleep timer"),
    Levels("levels", "Visuals"), Settings("settings", "Settings"), QueuePanel("queue-panel", "Queue panel"),
    UpNext("up-next", "Up next"), Download("download", "Download"),
    Play("play", "Play"), Pause("pause", "Pause"), Seek("seek", "Seek bar"), TrackRadio("track-radio", "Track radio"),
    Volume("volume", "Volume"), Transport("transport", "Playback controls"), Modes("modes", "Repeat and shuffle"),
    TrackInfo("track", "Track details"), Fireplace("fireplace", "Fireplace"), Clock("clock", "Clock"),
    Vu("vu", "Stereo VU meter");

    val ambient get() = this == Fireplace || this == Clock

    val children get() = when (this) {
        Transport -> listOf(Previous, Toggle, Next)
        Modes -> listOf(Repeat, Shuffle)
        TrackInfo -> listOf(Title, Artist, Album)
        else -> emptyList()
    }

    val button get() = !ambient && !metadata && !adjustable && this !in listOf(Artwork, Quality, QueuePanel, Vu)
    val progress get() = this == Timeline || this == Seek

    val adjustable get() = progress || this == Volume
    val metadata get() = this in listOf(TrackInfo, Title, Artist, Album, Text, Heading, Elapsed, Duration, Remaining)
    val id get() = "player-$key"
}

enum class LyricsMode(val key: String) {
    Artwork("artwork"), Sheet("sheet");

    // A tiny or missing artwork slot must never hide the only way to read lyrics.
    fun fits(width: Int, height: Int, television: Boolean) = this == Artwork &&
        width >= (if (television) 280 else 220) && height >= (if (television) 200 else 160)
}

enum class InfoStyle { Plain, Display, Engraved, Label, Sleeve }

enum class MediaPreset(val title: String, val design: GridArtwork, val finish: PlayerFinish = PlayerFinish.Graphite) {
    Cassette("Cassette deck", GridArtwork(style = "cassette", finish = "graphite", behind = true)),
    Pocket("Pocket cassette", GridArtwork(style = "cassette", finish = "berry", orientation = "vertical",
        mediaLabel = "track", behind = true)),
    Portable("Portable cassette", GridArtwork(style = "cassette", cassette = "portable", finish = "cobalt",
        orientation = "vertical", mediaLabel = "track", behind = true)),
    Recorder("Cassette recorder", GridArtwork(style = "cassette", cassette = "deck", finish = "silver",
        orientation = "vertical", mediaLabel = "track", behind = true)),
    Turntable("Record player (1.8)", GridArtwork(style = "turntable", finish = "walnut", behind = true), PlayerFinish.Walnut),
    Halo("Halo turntable (1.8)", GridArtwork(style = "turntable", finish = "graphite", deckDesign = "halo", behind = true)),
    Studio("Studio CD deck", GridArtwork(style = "cd", finish = "silver", mediaLabel = "track", behind = true)),
    Clear("Clear lid CD deck", GridArtwork(style = "cd", finish = "ivory", behind = true)),
    Disc("Portable CD player", GridArtwork(style = "cd", finish = "graphite", cd = "portable", behind = true))
}

enum class DeckKeyStyle(val key: String) {
    Outline("outline"), Deck("deck"), Round("round"), Rocker("rocker"), Square("square"), Bar("bar"),
    Piano("piano"), Lit("lit"), Keycap("keycap"), Glass("glass"), GlassRound("glass-round"), Recessed("recessed"), Push("push")
}

enum class DeckKeyFinish(val key: String, val face: Int, val lightInk: Boolean) {
    Silver("silver", 0xd6d4ca, false), Graphite("graphite", 0x424850, true), Bronze("bronze", 0x8c553a, true),
    Gold("gold", 0xe8c57e, false), Black("black", 0x212327, true), PianoBlack("piano-black", 0x111216, true)
}

enum class ClockFace { Modern, Serif, Mono, Midnight, Ivory, Railway;
    val analog get() = this == Midnight || this == Ivory || this == Railway
}
enum class ClockHands { Baton, Needle, Sword }
enum class ClockFormat { System, Twelve, TwentyFour }
enum class Decorations { December, Always, Off;
    fun visible(month: Int) = this == Always || this == December && month == 12
}

enum class TileAlign { Start, Center, End }

enum class TileFontWeight(val key: String, val title: String) {
    Regular("regular", "Regular"),
    Medium("medium", "Medium"),
    Semibold("semibold", "Semibold"),
    Bold("bold", "Bold"),
    Heavy("heavy", "Heavy")
}

enum class TileVisibility(val key: String, val title: String) {
    Always("always", "Always visible"),
    WhenPlaying("whenPlaying", "When playing"),
    WhenLyricsHidden("whenLyricsHidden", "When lyrics hidden"),
    WhenOnline("whenOnline", "When online")
}

enum class GridBackground(val key: String, val title: String) {
    Theme("theme", "Theme default"),
    AlbumBlur("albumBlur", "Album blur"),
    AlbumGradient("albumGradient", "Album gradient"),
    Mesh("mesh", "Color mesh"),
    OledBlack("oledBlack", "OLED black")
}

/** Stable v3 placeholders. Both the editor and renderer use the same vocabulary. */
enum class CaptionField(val token: String, val label: InterfaceLabel) {
    Title("{title}", InterfaceLabel.SortTrackTitle),
    Artist("{artist}", InterfaceLabel.MiniArtist),
    Album("{album}", InterfaceLabel.MiniAlbum),
    Elapsed("{elapsed}", InterfaceLabel.CaptionElapsed),
    Duration("{duration}", InterfaceLabel.SongLength),
    Remaining("{remaining}", InterfaceLabel.CaptionRemaining),
    Position("{position}", InterfaceLabel.CaptionPosition),
    Count("{count}", InterfaceLabel.SortTrackCount);

    // Selection offsets, like v3 string lengths, are in UTF-16 code units.
    fun insert(text: String, start: Int, end: Int): String? {
        val first = minOf(start, end)
        val last = maxOf(start, end)
        if (first < 0 || last > text.length || text.length - (last - first) + token.length > LIMIT) return null
        fun splitsPair(at: Int) = at in 1 until text.length && text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()
        if (splitsPair(first) || splitsPair(last)) return null
        return text.replaceRange(first, last, token)
    }

    companion object {
        const val LIMIT = 512
        internal val byToken = entries.associateBy { it.token }
        internal val pattern = Regex(entries.joinToString("|") { Regex.escape(it.token) })
    }
}

data class PlayerTile(val field: PlayerField, val x: Int, val y: Int, val w: Int, val h: Int,
                      val padding: Int = 0, val align: TileAlign = TileAlign.Start, val maxLines: Int = 1,
                      val template: String = "{title} · {artist}", val iconSize: Int? = null, val playIcon: Boolean = false,
                      val timeline: TimelineOptions = TimelineOptions(),
                      val rotary: Boolean? = null, val knobStyle: String? = null, val knobSize: Int? = null,
                      val playerFinish: PlayerFinish? = null, val artwork: GridArtwork = GridArtwork(),
                      val lyricsMode: LyricsMode? = null,
                      val buttonStyle: DeckKeyStyle? = null, val buttonFinish: DeckKeyFinish? = null,
                      val infoStyle: InfoStyle? = null, val appearance: TileAppearance = TileAppearance(),
                      val preview: Boolean = true, val knobOnly: Boolean = false,
                      val clockFace: ClockFace? = null, val hands: ClockHands? = null,
                      val clockFormat: ClockFormat? = null, val seconds: Boolean? = null,
                      val decorations: Decorations? = null, val still: Boolean? = null, val crackle: Boolean? = null,
                      val sectionTitle: String = "", val numberedTextId: String? = null,
                      val fontWeight: String? = null, val letterSpacing: Float? = null,
                      val textShadow: Boolean? = null, val textOutline: Boolean? = null,
                      val marquee: Boolean? = null, val curveAngle: Float? = null, val curveRadius: Float? = null,
                      val cornerRadius: Int? = null, val backgroundTint: String? = null,
                      val backgroundOpacity: Int? = null, val borderHalfSteps: Int? = null,
                      val zIndex: Int? = null, val visibility: String? = null,
                      val keyArt: String? = null, val typeArt: String? = null, val rim: String? = null) {
    // 1.8 permits several independent captions. Never renumber surviving tiles after deletion.
    val id get() = numberedTextId ?: field.id
    val editorTitle get() = numberedTextId?.let { "Custom text " + it.substringAfterLast('-') } ?: field.title
    // The 1.8 heading and the optional button label are independent v3 fields.
    val customTitle get() = sectionTitle.trim().ifEmpty { null }
    val displayTitle get() = customTitle ?: field.title
    val contentPadding get() = appearance.fractionalPadding?.toFloat() ?: padding.toFloat()

    fun withPadding(value: Double) = copy(padding = value.toInt(),
        appearance = appearance.copy(fractionalPadding = value.takeIf { it % 1.0 != 0.0 }))

    val buttonLabel get() = if (appearance.showLabel == true)
        appearance.labelName?.trim()?.ifEmpty { null } ?: displayTitle else null
    val heading get() = customTitle?.takeUnless {
        it == buttonLabel || field == PlayerField.More || field == PlayerField.Lyrics || field == PlayerField.UpNext
    }

    // Follow the listener's level, not the two changing deck gains in a crossfade.
    fun fireplaceVolume(rendering: Boolean, localVolume: Int?): Float {
        if (field != PlayerField.Fireplace || still == true || crackle != true || !rendering ||
            localVolume == null || localVolume !in 1..100) return 0f
        return .22f * (localVolume / 100f)
    }

    val layer get() = when {
        field == PlayerField.Fireplace -> -2
        field == PlayerField.Artwork && artwork.behind == true -> -1
        else -> 0
    }
    val backdrop get() = layer < 0
    // v3 stores only the two finishes. Infer the link without rewriting imported defaults.
    private val hardware get() = field == PlayerField.Artwork && (artwork.hasTransport || artwork.style == "turntable")
    val extendMaterial: PlayerFinish? get() = if (!hardware) null else
        PlayerFinish.entries.firstOrNull { it.palette != null && it.key == artwork.finish }
            ?: playerFinish?.takeIf { it.palette != null }
    val finishLinked get() = hardware && playerFinish?.palette != null && playerFinish.key == artwork.finish

    fun extendingFinish(on: Boolean): PlayerTile {
        val material = extendMaterial ?: return this
        return if (on) copy(playerFinish = material, artwork = artwork.copy(finish = material.key))
            else if (finishLinked) copy(playerFinish = PlayerFinish.Theme) else this
    }

    fun withBackground(finish: PlayerFinish) = copy(playerFinish = finish,
        artwork = if (finishLinked && finish.palette != null) artwork.copy(finish = finish.key) else artwork)

    fun withArtworkFinish(finish: String?): PlayerTile {
        val match = PlayerFinish.entries.firstOrNull { it.key == finish && it != PlayerFinish.Frosted }
        return copy(artwork = artwork.copy(finish = finish),
            playerFinish = if (finishLinked && match != null) match else playerFinish)
    }

    val showsFader get() = field.progress && rotary != true && timeline.style == SeekStyle.Fader
    fun withSeekStyle(style: SeekStyle) = copy(rotary = false, timeline = timeline.copy(seekStyle = style))

    fun keyStyle(art: GridArtwork?): DeckKeyStyle? {
        if (!field.button) return null
        return buttonStyle ?: art?.defaultKey ?: DeckKeyStyle.Square.takeIf {
            appearance.buttonColor != null || appearance.buttonIconColor != null ||
                appearance.showLabel == true || appearance.customKey ||
                appearance.glyph != null && appearance.glyph != "default"
        }
    }
    val clampedCurveAngle: Float get() = (curveAngle?.takeIf { it.isFinite() } ?: 0f).coerceIn(MIN_CURVE_ANGLE, MAX_CURVE_ANGLE).let { if (it == 0f) 0f else it }
    val clampedCurveRadius: Float get() = (curveRadius?.takeIf { it.isFinite() } ?: 1f).coerceIn(MIN_CURVE_RADIUS, MAX_CURVE_RADIUS)
    val clampedLetterSpacing: Float? get() = letterSpacing?.takeIf { it.isFinite() }?.coerceIn(MIN_LETTER_SPACING, MAX_LETTER_SPACING)?.let { if (it == 0f) 0f else it }

    // Keep exact half-dp steps for v5, and write whole widths as integers for older clients.
    val borderWidth: Number? get() = borderHalfSteps?.let { if (it % 2 == 0) it / 2 else it / 2f }
    val borderDp: Float get() = (borderHalfSteps ?: 0) / 2f
    internal val legacyBorder get() = borderHalfSteps == null || (borderHalfSteps in 0..12 && borderHalfSteps % 2 == 0)

    fun clamped(inSkin: Boolean = false): PlayerTile = copy(
        letterSpacing = letterSpacing?.let { if (it.isFinite()) it.coerceIn(MIN_LETTER_SPACING, MAX_LETTER_SPACING).let { v -> if (v == 0f) 0f else v } else it },
        curveAngle = curveAngle?.let { if (it.isFinite()) it.coerceIn(MIN_CURVE_ANGLE, MAX_CURVE_ANGLE).let { v -> if (v == 0f) 0f else v } else it },
        curveRadius = curveRadius?.let { if (it.isFinite()) it.coerceIn(MIN_CURVE_RADIUS, MAX_CURVE_RADIUS) else it },
        cornerRadius = cornerRadius?.coerceIn(0, 48),
        backgroundOpacity = backgroundOpacity?.coerceIn(0, 100),
        borderHalfSteps = borderHalfSteps?.let {
            if (inSkin) it.coerceIn(0, 16) else ((it.coerceIn(0, 12) + 1) / 2) * 2
        },
        zIndex = zIndex?.coerceIn(-50, 50)
    )

    fun isVisible(playing: Boolean, lyricsVisible: Boolean, online: Boolean): Boolean = when (visibility) {
        TileVisibility.WhenPlaying.key -> playing
        TileVisibility.WhenLyricsHidden.key -> !lyricsVisible
        TileVisibility.WhenOnline.key -> online
        else -> true
    }

    val diameter get() = knobSize ?: iconSize ?: if (field == PlayerField.Volume) 48 else 38
    val valid get() = (numberedTextId == null || field == PlayerField.Text && numberedText.matches(numberedTextId)) &&
        (field == PlayerField.Clock || clockFace == null && hands == null && clockFormat == null && seconds == null) &&
        (field == PlayerField.Fireplace || decorations == null && still == null && crackle == null) &&
        (preview || field == PlayerField.UpNext) && x in 0..29 && y in 0..39 && w in 1..30-x && h in 1..40-y &&
        padding in 0..32 && (appearance.fractionalPadding?.toInt() ?: padding) == padding && maxLines in 0..8 && template.length <= CaptionField.LIMIT && sectionTitle.length <= 64 &&
        (if (field == PlayerField.TrackInfo) h else w) >= field.children.size &&
        appearance.valid(field) && (field.metadata || infoStyle == null) &&
        (field.button || buttonStyle == null && buttonFinish == null) &&
        (lyricsMode == null || field == PlayerField.Lyrics) &&
        artwork.valid && (field == PlayerField.Artwork || playerFinish == null && artwork == GridArtwork()) &&
        (!knobOnly || field == PlayerField.Volume && rotary == true) &&
        (field.adjustable || rotary == null && knobStyle == null && knobSize == null) &&
        (knobStyle == null || knobStyle == "listening-room") && diameter in 12..512 &&
        (field.progress || timeline == TimelineOptions()) &&
        (iconSize == null || iconSize in 12..64) && (!playIcon || appearance.glyph == null && field in listOf(PlayerField.Toggle, PlayerField.Play, PlayerField.Pause, PlayerField.Transport)) &&
        (fontWeight == null || field.metadata && fontWeight in fontWeights) &&
        (letterSpacing == null || field.metadata && letterSpacing.isFinite()) &&
        (textShadow == null || field.metadata) &&
        (textOutline == null || field.metadata) &&
        (marquee == null || field.metadata) &&
        (keyArt == null || field.button && keyArt in KEY_ART) &&
        (typeArt == null || field.metadata && typeArt in TYPE_ART) &&
        (rim == null || field.canFollowRim && rim in listOf("above", "below")) &&
        (curveAngle == null || field.metadata && curveAngle.isFinite()) &&
        (curveRadius == null || field.metadata && curveRadius.isFinite()) &&
        (cornerRadius == null || cornerRadius in 0..48) &&
        (backgroundTint == null || TileAppearance.color.matches(backgroundTint)) &&
        (backgroundOpacity == null || backgroundOpacity in 0..100) &&
        (borderHalfSteps == null || borderHalfSteps in 0..16) &&
        (zIndex == null || zIndex in -50..50) &&
        (visibility == null || visibility in visibilities)
    // Expand only for display. The editor and exported JSON retain a single grouped control.
    fun displayTiles(): List<PlayerTile> {
        val parts = field.children
        if (parts.isEmpty()) return listOf(this)
        val column = field == PlayerField.TrackInfo
        val span = if (column) h else w
        return parts.mapIndexed { i, child ->
            val start = span * i / parts.size
            val length = span * (i + 1) / parts.size - start
            val heading = if (i == 0) sectionTitle else ""
            if (column) copy(field = child, y = y + start, h = length, sectionTitle = heading,
                appearance = if (i == 0 || !appearance.hasCaption) appearance else
                    appearance.copy(showLabel = null, labelPosition = null, labelName = null))
            else copy(field = child, sectionTitle = heading, x = x + start, w = length, playIcon = playIcon && child == PlayerField.Toggle)
        }
    }

    fun overlaps(b: PlayerTile) = x < b.x + b.w && b.x < x + w && y < b.y + b.h && b.y < y + h

    fun dragged(dx: Int, dy: Int, resize: Boolean): PlayerTile {
        if (!valid) return this
        val horizontal = dx.coerceIn(-30, 30)
        val vertical = dy.coerceIn(-40, 40)
        return if (resize) copy(w = (w + horizontal).coerceIn(1, 30 - x), h = (h + vertical).coerceIn(1, 40 - y))
            else copy(x = (x + horizontal).coerceIn(0, 30 - w), y = (y + vertical).coerceIn(0, 40 - h))
    }

    fun caption(title: String, artist: String, album: String, index: Int, count: Int,
                position: Long = 0, duration: Long = 0, moreUnknown: Boolean = false): String = when (field) {
        PlayerField.Title -> title
        PlayerField.Artist -> artist
        PlayerField.Album -> album
        PlayerField.Heading -> "Now Playing  ·  ${index + 1} / $count" + if (moreUnknown) "+" else ""
        PlayerField.Text -> CaptionField.pattern.replace(template) { match ->
            when (CaptionField.byToken.getValue(match.value)) {
                CaptionField.Title -> title
                CaptionField.Artist -> artist
                CaptionField.Album -> album
                CaptionField.Elapsed -> elapsed.stamp(position, duration)
                CaptionField.Duration -> total.stamp(position, duration)
                CaptionField.Remaining -> remaining.stamp(position, duration).removePrefix("−")
                CaptionField.Position -> (index + 1).toString()
                CaptionField.Count -> count.toString() + if (moreUnknown) "+" else ""
            }
        }
        else -> field.title
    }

    companion object {
        const val MIN_LETTER_SPACING = -1f
        const val MAX_LETTER_SPACING = 6f
        const val MIN_CURVE_ANGLE = -180f
        const val MAX_CURVE_ANGLE = 180f
        const val MIN_CURVE_RADIUS = 0.6f
        const val MAX_CURVE_RADIUS = 2.5f
        internal val fontWeights = TileFontWeight.entries.mapTo(mutableSetOf()) { it.key }
        internal val visibilities = TileVisibility.entries.mapTo(mutableSetOf()) { it.key }
        private val numberedText = Regex("player-text-([2-9]|[1-9][0-9]+)")
        private val elapsed = TimelineOptions(showDuration = false)
        private val total = TimelineOptions(showElapsed = false)
        private val remaining = TimelineOptions(showElapsed = false, showDuration = false, showRemaining = true)
    }
}

/** Visible housing inside a full-grid backdrop. The final 18% of a cassette or
 * CD plate is hidden when the layout supplies its own transport. */
data class DeckWindow(val left: Int, val top: Int, val right: Int, val bottom: Int,
                      val vertical: Boolean, val cropped: Boolean)

// Keep navigation and the transport available even after a quick edit.
val shortcutFields = listOf(PlayerField.Favorite, PlayerField.Lyrics, PlayerField.Playlist,
    PlayerField.Queue, PlayerField.Output, PlayerField.Download, PlayerField.Sleep,
    PlayerField.TrackRadio, PlayerField.Levels, PlayerField.Settings, PlayerField.Shuffle, PlayerField.Repeat)

/** Portable player grid. Editing uses integer cells so rotation never rounds the saved values. */
class PlayerGrid private constructor(
    val tiles: List<PlayerTile>,
    val backgroundTreatment: String? = null,
    val backdropDim: Int? = null,
    val backdropBlur: Int? = null,
    val skin: PlayerSkin? = null,
    val studio: LayoutStudio = LayoutStudio()
) {
    val usesStudio get() = studio != LayoutStudio() || tiles.any { it.usesStudio }
    fun withStudio(value: LayoutStudio): PlayerGrid {
        require(value.valid(tiles))
        return PlayerGrid(tiles, backgroundTreatment, backdropDim, backdropBlur, skin, value)
    }

    internal fun rearranged(items: List<PlayerTile>) =
        PlayerGrid(items, backgroundTreatment, backdropDim, backdropBlur, skin, studio)
            .takeIf { grid -> items.all(grid::accepts) }

    // Selection is editor state. Persist the ordinary tile properties so another
    // device can open the layout without knowing about temporary selections.
    fun styleItems(ids: Set<String>, change: (PlayerTile) -> PlayerTile): PlayerGrid = checked(tiles.map { tile ->
        if (tile.id !in ids || locked(tile.field)) tile
        else change(tile).also {
            require(it.id == tile.id && it.field == tile.field &&
                it.x == tile.x && it.y == tile.y && it.w == tile.w && it.h == tile.h)
        }
    }, backgroundTreatment, backdropDim, backdropBlur, skin, studio)

    fun withLcd(tint: LcdPanel?, ids: Set<String> = tiles.map { it.id }.toSet()) = styleItems(ids) { tile ->
        if (tile.rim != null || !tile.field.supportsLcd || tile.rotary == true) tile
        else tile.copy(appearance = tile.appearance.copy(lcdPanel = tint))
    }

    fun withSkin(design: PlayerSkin?): PlayerGrid {
        // Only an explicit downgrade to v3/v4 needs to round a skin's wider or fractional borders.
        val next = if (skin != null && design == null) tiles.map { if (it.legacyBorder) it else it.clamped() } else tiles
        return PlayerGrid(next, backgroundTreatment, backdropDim, backdropBlur, design, studio)
    }

    fun locked(field: PlayerField) = skin?.locks?.contains(field.skinLayer) == true

    /** Replace an action in its existing slot. If already present, exchange the
     * two actions. Geometry, key finishes and hit regions belong to the slot. */
    fun changingShortcut(from: PlayerField, to: PlayerField): PlayerGrid? {
        val source = item(from) ?: return null
        if (from !in shortcutFields || to !in shortcutFields || locked(from) || locked(to)) return null
        if (from == to) return this
        if (tiles.any { to in it.field.children }) return null
        val other = item(to)
        fun PlayerTile.rebind(field: PlayerField, action: PlayerTile?) = copy(
            field = field, sectionTitle = action?.sectionTitle.orEmpty(), lyricsMode = action?.lyricsMode,
            appearance = appearance.copy(labelName = action?.appearance?.labelName, glyph = action?.appearance?.glyph)
        )
        val changed = tiles.map {
            when (it.field) {
                from -> it.rebind(to, other)
                to -> it.rebind(from, source)
                else -> it
            }
        }
        if (!changed.all { it.valid }) return null
        return PlayerGrid(changed, backgroundTreatment, backdropDim, backdropBlur, skin, studio.remap {
            when (it) { from.id -> to.id; to.id -> from.id; else -> it }
        })
    }

    val shortcuts get() = tiles.filter { it.field in shortcutFields }
        .sortedWith(compareBy({ it.y }, { it.x }))

    fun moveLayer(layer: String, dx: Int, dy: Int) = moveItems(layerIds(layer), dx, dy)

    internal fun layerIds(layer: String) = tiles.filter { it.field.skinLayer == layer }.map { it.id }.toSet()

    // Moving has to be all-or-nothing. Never shift just the unlocked half
    // of a selection if a lock was restored by Undo.
    fun moveItems(ids: Set<String>, dx: Int, dy: Int): PlayerGrid? {
        if (ids.isEmpty() || ids.any { id -> item(id)?.let { locked(it.field) } != false }) return null
        val moved = tiles.map { if (it.id in ids) it.copy(x = it.x + dx, y = it.y + dy) else it }
        return PlayerGrid(moved, backgroundTreatment, backdropDim, backdropBlur, skin, studio)
            .takeIf { next -> moved.all { it.valid && next.accepts(it) } }
    }

    // A skin is a batch edit to ordinary v3 tiles. Keep geometry, custom colors,
    // captions, per-target data and unknown-to-the-panel options intact.
    val transportKeys get() = tiles.filter { it.field in setOf(PlayerField.Transport, PlayerField.Toggle,
        PlayerField.Play, PlayerField.Pause, PlayerField.Next, PlayerField.Previous) }

    fun skin(material: PlayerFinish? = null, keys: DeckKeyFinish? = null,
             shape: DeckKeyStyle? = null, text: InfoStyle? = null): PlayerGrid {
        val controls = transportKeys
        return PlayerGrid(tiles.map { tile ->
            when {
                material != null && tile.field == PlayerField.Artwork -> tile.withBackground(material)
                tile in controls -> tile.copy(buttonFinish = keys ?: tile.buttonFinish,
                    buttonStyle = shape ?: tile.buttonStyle ?: keys?.let { DeckKeyStyle.Round })
                text != null && tile.field in listOf(PlayerField.Title, PlayerField.Artist, PlayerField.Album,
                    PlayerField.TrackInfo) -> tile.copy(infoStyle = text)
                else -> tile
            }
        }, backgroundTreatment, backdropDim, backdropBlur, skin, studio)
    }

    val effectiveBackground get() = GridBackground.entries.firstOrNull { it.key == backgroundTreatment } ?: GridBackground.Theme
    val hasCustomBackground get() = (backgroundTreatment != null && backgroundTreatment != GridBackground.Theme.key) ||
        (backdropDim != null && backdropDim > 0) || (backdropBlur != null && backdropBlur > 0)
    // A layout with just one dedicated key still needs an accessible way to do both.
    val displayTiles = tiles.flatMap { it.displayTiles() }
    private val hasToggle = displayTiles.any { it.field == PlayerField.Toggle }
    val splitTransport get() = !hasToggle &&
        item(PlayerField.Play) != null && item(PlayerField.Pause) != null
    val immersive get() = item(PlayerField.Fireplace)?.let { it.w == 30 && it.h == 40 && it.contentPadding == 0f } == true
    val needsToggle get() = !immersive && !hasToggle && !splitTransport

    // Recognize the 1.8 control arrangements, including imported copies. Keep
    // custom-sized art and the editor's full backdrop hit area untouched.
    val deckWindow: DeckWindow? get() {
        val art = item(PlayerField.Artwork) ?: return null
        if (!art.backdrop || art.w != 30 || art.h != 40) return null
        val toggle = item(PlayerField.Toggle) ?: return null
        val tape = art.artwork.style == "cassette"
        val cd = art.artwork.style == "cd"
        val halo = art.artwork.deckDesign == "halo" && art.artwork.style == "turntable"
        if (!tape && !cd && !halo) return null
        val vertical = tape && art.artwork.vertical
        fun region(left: Int, top: Int, right: Int, bottom: Int) =
            DeckWindow(left, top, right, bottom, vertical, !halo)
        return when {
            item(PlayerField.QueuePanel)?.x == 18 && toggle.y == 32 -> region(3, 1, 16, 21)
            vertical && toggle.x == 23 && toggle.y == 5 -> region(1, 5, 22, 29)
            tape && toggle.y == 31 -> region(0, 6, 30, 21)
            cd && toggle.y == 23 -> region(0, 8, 30, 23)
            cd && toggle.y == 31 -> region(0, 4, 30, 24)
            halo && toggle.y == 35 -> region(0, 5, 30, 27)
            else -> null
        }
    }
    val usesWaveform get() = tiles.any { it.field.progress && it.rotary != true && it.lcd == null && it.timeline.style == SeekStyle.Waveform }
    fun item(field: PlayerField) = tiles.firstOrNull { it.field == field }
    fun item(id: String) = tiles.firstOrNull { it.id == id }
    fun accepts(tile: PlayerTile) = tile.valid && (skin != null || tile.legacyBorder) &&
        (tile.rim == null || item(PlayerField.Artwork) != null && tiles.none { it.id != tile.id && it.rim == tile.rim }) &&
        tiles.none {
        it.id != tile.id && (it.field in tile.field.children || tile.field in it.field.children ||
            !it.backdrop && !tile.backdrop && it.overlaps(tile))
    }

    fun putting(tile: PlayerTile): PlayerGrid? {
        val clamped = tile.clamped(inSkin = skin != null)
        val next = when (clamped.field) {
            PlayerField.Volume -> if (clamped.rotary == true) clamped else clamped.copy(knobOnly = false)
            PlayerField.Artwork -> clamped.copy(artwork = clamped.artwork.compatibleColors())
            else -> clamped
        }
        if (!accepts(next)) return null
        return PlayerGrid(
            if (item(next.id) == null) tiles + next else tiles.map { if (it.id == next.id) next else it },
            backgroundTreatment, backdropDim, backdropBlur, skin, studio
        )
    }

    // Only explicit editor moves may displace an existing tile. Imports and normal
    // insertion keep their strict overlap checks.
    fun placing(tile: PlayerTile): PlayerGrid? {
        if (locked(tile.field)) return null
        putting(tile)?.let { return it }
        val old = item(tile.id) ?: return null
        if (old.backdrop || tile.backdrop || old.w != tile.w || old.h != tile.h) return null
        val partner = tiles.singleOrNull {
            it.id != tile.id && !it.backdrop && it.x == tile.x && it.y == tile.y && it.w == tile.w && it.h == tile.h
        } ?: return null
        if (locked(partner.field)) return null
        val moved = partner.copy(x = old.x, y = old.y)
        val result = PlayerGrid(tiles.map { if (it.id == partner.id) moved else it }, backgroundTreatment, backdropDim, backdropBlur, skin, studio).putting(tile) ?: return null
        return result.takeIf { it.accepts(moved) }
    }

    fun removing(field: PlayerField) = removing(field.id)
    fun removing(id: String): PlayerGrid? =
        if (tiles.size == 1 || item(id)?.let { locked(it.field) } != false ||
            id == PlayerField.Artwork.id && tiles.any { it.rim != null && locked(it.field) }) null else PlayerGrid(
            tiles.filterNot { it.id == id }.map { if (id == PlayerField.Artwork.id && it.rim != null) it.copy(rim = null) else it },
            backgroundTreatment, backdropDim, backdropBlur, skin, studio.remap { it.takeUnless { key -> key == id } })

    fun withBackground(treatment: String? = backgroundTreatment, dim: Int? = backdropDim, blur: Int? = backdropBlur): PlayerGrid? {
        if (treatment != null && treatment !in backgrounds) return null
        if (dim != null && dim !in 0..100) return null
        if (blur != null && blur !in 0..100) return null
        return PlayerGrid(tiles, treatment, dim, blur, skin, studio)
    }

    override fun equals(other: Any?): Boolean = other is PlayerGrid &&
        tiles == other.tiles &&
        backgroundTreatment == other.backgroundTreatment &&
        backdropDim == other.backdropDim &&
        backdropBlur == other.backdropBlur && skin == other.skin && studio == other.studio

    override fun hashCode(): Int {
        var result = tiles.hashCode()
        result = 31 * result + (backgroundTreatment?.hashCode() ?: 0)
        result = 31 * result + (backdropDim ?: 0)
        result = 31 * result + (backdropBlur ?: 0)
        return 31 * (31 * result + (skin?.hashCode() ?: 0)) + studio.hashCode()
    }

    fun newTile(field: PlayerField): PlayerTile {
        val tile = PlayerTile(field, 0, 0, 5, 3)
        if (field != PlayerField.Text || item(field.id) == null) return tile
        val used = tiles.mapTo(mutableSetOf()) { it.id }
        var n = 2
        while ("player-text-$n" in used) n++
        return tile.copy(numberedTextId = "player-text-$n")
    }

    fun canAdd(field: PlayerField) = !locked(field) && (field == PlayerField.Text || item(field) == null && tiles.none {
        field in it.field.children || it.field in field.children
    })

    fun free(field: PlayerField, below: PlayerTile? = null): PlayerTile? {
        if (!canAdd(field)) return null
        if (field == PlayerField.Fireplace) return PlayerTile(field, 0, 0, 30, 40)
        val (width, height) = when {
            field == PlayerField.Clock -> 8 to 6
            field == PlayerField.Vu -> 18 to 6
            field == PlayerField.Artwork -> 16 to 16
            field == PlayerField.QueuePanel -> 12 to 16
            field == PlayerField.UpNext -> 18 to 12
            field.adjustable -> 20 to 4
            field == PlayerField.TrackInfo -> 16 to 6
            field == PlayerField.Transport -> 15 to 5
            field.metadata -> 14 to 2
            else -> 5 to 4
        }
        val seed = newTile(field)
        if (below != null) return seed.copy(x = below.x, y = below.y + below.h, w = below.w, h = height).takeIf(::accepts)
        for ((w, h) in listOf(width to height, 5 to 3, 3 to 2)) {
            for (y in 0..40-h) for (x in 0..30-w) {
                val tile = seed.copy(x = x, y = y, w = w, h = h)
                if (accepts(tile)) return tile
            }
        }
        return null
    }

    // The wide starter has only a one-cell gutter. Propose a row at the bottom
    // of its queue when there is no free slot. Keep imports and moves strict.
    fun suggestedItem(field: PlayerField): PlayerTile? {
        free(field)?.let { return it }
        val queue = item(PlayerField.QueuePanel) ?: return null
        val height = when {
            field == PlayerField.Clock || field == PlayerField.Vu -> 6
            field == PlayerField.TrackInfo -> 6
            field == PlayerField.UpNext || field == PlayerField.Artwork -> 12
            field.metadata -> 3
            else -> 5
        }
        val width = minOf(queue.w, when {
            field == PlayerField.Clock -> 8
            field == PlayerField.Vu -> 18
            field.button && field.children.isEmpty() -> 5
            else -> 15
        })
        val tile = newTile(field).copy(x = queue.x, y = queue.y + queue.h - height, w = width, h = height)
        return tile.takeIf { width >= 3 && adding(it) != null }
    }

    fun adding(tile: PlayerTile): PlayerGrid? {
        if (locked(tile.field) || !canAdd(tile.field) || item(tile.id) != null) return null
        putting(tile)?.let { return it }
        val queue = item(PlayerField.QueuePanel) ?: return null
        if (locked(queue.field)) return null
        val remaining = tile.y - queue.y
        if (!tile.valid || remaining < 12 || remaining * 2 < queue.h ||
            tile.x < queue.x || tile.x + tile.w > queue.x + queue.w ||
            tile.y + tile.h > queue.y + queue.h) return null
        return putting(queue.copy(h = remaining))?.putting(tile)
    }

    fun encode(): String {
        val sections = JSONArray()
        tiles.forEach { tile ->
            val row = JSONObject().put("id", tile.id).put("title", tile.sectionTitle).put("preview", tile.preview)
                .put("grid", JSONObject().put("x", tile.x).put("y", tile.y).put("w", tile.w).put("h", tile.h))
                .put("padding", tile.appearance.fractionalPadding ?: tile.padding).put("align", tile.align.name.lowercase()).put("maxLines", tile.maxLines)
            tile.clockFace?.let { row.put("clockFace", it.name.lowercase()) }
            tile.hands?.let { row.put("hands", it.name.lowercase()) }
            tile.clockFormat?.let { row.put("clockFormat", it.name.lowercase()) }
            tile.seconds?.let { row.put("seconds", it) }
            tile.decorations?.let { row.put("decorations", it.name.lowercase()) }
            tile.still?.let { row.put("still", it) }
            tile.crackle?.let { row.put("crackle", it) }
            if (tile.field == PlayerField.Text) row.put("template", tile.template)
            if (tile.playIcon) row.put("icon", "play")
            tile.iconSize?.let { row.put("iconSize", it) }
            tile.artwork.encode(row)
            tile.appearance.encode(row)
            tile.infoStyle?.let { row.put("infoStyle", it.name.lowercase()) }
            tile.buttonStyle?.let { row.put("buttonStyle", it.key) }
            tile.buttonFinish?.let { row.put("buttonFinish", it.key) }
            tile.lyricsMode?.let { row.put("lyricsMode", it.key) }
            tile.playerFinish?.let { row.put("playerFinish", it.key) }
            tile.rotary?.let { row.put("rotary", it) }
            tile.knobStyle?.let { row.put("knobStyle", it) }
            tile.knobSize?.let { row.put("knobSize", it) }
            tile.timeline.seekStyle?.let { row.put("seekStyle", it.key) }
            tile.timeline.showElapsed?.let { row.put("showElapsed", it) }
            tile.timeline.showDuration?.let { row.put("showDuration", it) }
            tile.timeline.showRemaining?.let { row.put("showRemaining", it) }
            tile.fontWeight?.let { row.put("fontWeight", it) }
            tile.clampedLetterSpacing?.let { row.put("letterSpacing", it.toDouble()) }
            tile.textShadow?.let { row.put("textShadow", it) }
            tile.textOutline?.let { row.put("textOutline", it) }
            tile.marquee?.let { row.put("marquee", it) }
            tile.curveAngle?.let { row.put("curveAngle", tile.clampedCurveAngle.toDouble()) }
            tile.curveRadius?.let { row.put("curveRadius", tile.clampedCurveRadius.toDouble()) }
            tile.cornerRadius?.let { row.put("cornerRadius", it) }
            tile.backgroundTint?.let { row.put("backgroundTint", it) }
            tile.backgroundOpacity?.let { row.put("backgroundOpacity", it) }
            tile.borderWidth?.let { row.put("borderWidth", it) }
            tile.zIndex?.let { row.put("zIndex", it) }
            tile.visibility?.let { row.put("visibility", it) }
            tile.keyArt?.let { row.put("keyArt", it) }
            tile.typeArt?.let { row.put("typeArt", it) }
            tile.rim?.let { row.put("rim", it) }
            sections.put(row)
        }
        return JSONObject().put("format", FORMAT).put("version", if (usesStudio) 6 else if (skin != null) 5 else if (tiles.any { it.field.ambient }) 4 else 3).put("sections", sections).apply {
            if (studio != LayoutStudio()) put("studio", studio.encode())
            skin?.let { put("skin", it.encode()) }
            backgroundTreatment?.let { put("backgroundTreatment", it) }
            backdropDim?.let { put("backdropDim", it) }
            backdropBlur?.let { put("backdropBlur", it) }
        }.toString()
    }

    companion object {
        private const val FORMAT = "droppedneedle-player-layout"
        private val backgrounds = GridBackground.entries.mapTo(mutableSetOf()) { it.key }
        private val rootFields = setOf("studio", "skin", "format", "version", "sections", "backgroundTreatment", "backdropDim", "backdropBlur")
        private val fields = setOf("keyArt", "typeArt", "rim", "clockFace", "hands", "clockFormat", "seconds", "decorations", "still", "crackle", "infoStyle", "buttonStyle", "buttonFinish", "id", "title", "preview", "grid", "align", "padding", "maxLines", "template", "iconSize", "icon",
            "playerFinish", "lyricsMode", "rotary", "knobStyle", "knobSize", "seekStyle", "showElapsed", "showDuration", "showRemaining",
            "fontWeight", "letterSpacing", "textShadow", "textOutline", "marquee", "curveAngle", "curveRadius",
            "cornerRadius", "backgroundTint", "backgroundOpacity", "borderWidth", "zIndex", "visibility") + GridArtwork.keys + TileAppearance.keys
        private fun JSONObject.only(keys: Set<String>) = keys().asSequence().all(keys::contains)
        private fun JSONObject.integer(key: String, default: Int? = null): Int =
            if (!has(key) && default != null) default else get(key) as Int
        private fun JSONObject.borderHalfSteps(version: Int): Int? {
            if (!has("borderWidth")) return null
            if (version < 5) return integer("borderWidth").also { require(it in 0..6) } * 2
            val width = (get("borderWidth") as Number).toDouble()
            require(width in 0.0..8.0 && width % 0.5 == 0.0)
            return (width * 2).toInt()
        }

        private fun JSONObject.optionalFloat(key: String): Float? {
            if (!has(key)) return null
            val raw = get(key)
            require(raw is Number)
            val parsed = raw.toFloat()
            require(parsed.isFinite())
            return if (parsed == 0f) 0f else parsed
        }

        fun decode(raw: String?): PlayerGrid? = decode(raw, importWeb = false)

        // The original Community editor wrote optional fields outside the native v3
        // schema. Only explicit file/QR imports may upgrade these to Studio fields.
        internal fun importLayout(raw: String?): PlayerGrid? = decode(raw, importWeb = true)

        private fun decode(raw: String?, importWeb: Boolean): PlayerGrid? = runCatching {
            require(raw != null && raw.length <= 65536 && raw.toByteArray().size <= 65536)
            val parser = org.json.JSONTokener(raw)
            val value = parser.nextValue() as JSONObject
            require(parser.nextClean().code == 0)
            require(value.only(rootFields) && value.get("format") == FORMAT)
            val version = value.integer("version")
            require(version == 6 || version in 2..5 && (version == 5) == value.has("skin") && !value.has("studio"))
            val studio = if (value.has("studio")) LayoutStudio.read(value.getJSONObject("studio")) else LayoutStudio()
            val skin = if (value.has("skin")) PlayerSkin.read(value.getJSONObject("skin")) else null
            val backgroundTreatment = if (value.has("backgroundTreatment")) value.get("backgroundTreatment") as String else null
            val backdropDim = if (value.has("backdropDim")) value.integer("backdropDim") else null
            val backdropBlur = if (value.has("backdropBlur")) value.integer("backdropBlur") else null
            val rows = value.getJSONArray("sections")
            require(rows.length() in 1..(30 * 40 + 2))
            val tiles = List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val id = row.get("id") as String
                val numbered = id.takeIf { it.startsWith("player-text-") }
                val field = if (numbered != null) PlayerField.Text else PlayerField.entries.first { it.id == id }
                require(field != PlayerField.Vu || version >= 3)
                require(row.only(fields))
                val box = row.getJSONObject("grid")
                require(box.only(setOf("x", "y", "w", "h")))
                fun unit(key: String) = box.integer(key).also { require(it in 0..40) } * (if (version == 2) 2 else 1)
                val align = if (!row.has("align")) TileAlign.Start else TileAlign.entries.first { it.name.lowercase() == row.get("align") }
                require(!row.has("template") || field == PlayerField.Text)
                val template = if (row.has("template")) row.get("template") as String else "{title} · {artist}"
                val appearance = TileAppearance.decode(row, field)
                fun flag(key: String) = if (row.has(key)) row.get(key) as Boolean else null
                val style = if (row.has("seekStyle")) SeekStyle.entries.first { it.key == row.get("seekStyle") } else null
                val timeline = TimelineOptions(style, flag("showElapsed"), flag("showDuration"), flag("showRemaining"))
                PlayerTile(field, unit("x"), unit("y"), unit("w"), unit("h"), appearance.fractionalPadding?.toInt() ?: row.integer("padding", 0),
                    align, row.integer("maxLines", if (version == 3 && field.metadata) 0 else 1), template, if (row.has("iconSize")) row.integer("iconSize") else null, row.has("icon") && appearance.glyph == null, timeline,
                    flag("rotary"), if (row.has("knobStyle")) row.get("knobStyle") as String else null,
                    if (row.has("knobSize")) row.integer("knobSize") else null,
                    if (row.has("playerFinish")) PlayerFinish.entries.first { it.key == row.get("playerFinish") } else null, GridArtwork.decode(row),
                    if (row.has("lyricsMode")) LyricsMode.entries.first { it.key == row.get("lyricsMode") } else null,
                    if (row.has("buttonStyle")) DeckKeyStyle.entries.first { it.key == row.get("buttonStyle") } else null,
                    if (row.has("buttonFinish")) DeckKeyFinish.entries.first { it.key == row.get("buttonFinish") } else null,
                    if (row.has("infoStyle")) InfoStyle.entries.first { it.name.lowercase() == row.get("infoStyle") } else null, appearance, row.get("preview") as Boolean,
                    clockFace = row.opt("clockFace")?.let { value -> ClockFace.entries.first { it.name.lowercase() == value } },
                    hands = row.opt("hands")?.let { value -> ClockHands.entries.first { it.name.lowercase() == value } },
                    clockFormat = row.opt("clockFormat")?.let { value -> ClockFormat.entries.first { it.name.lowercase() == value } },
                    seconds = row.opt("seconds") as Boolean?,
                    decorations = row.opt("decorations")?.let { value -> Decorations.entries.first { it.name.lowercase() == value } },
                    still = row.opt("still") as Boolean?, crackle = row.opt("crackle") as Boolean?,
                    sectionTitle = row.get("title") as String, numberedTextId = numbered,
                    fontWeight = if (row.has("fontWeight")) row.get("fontWeight") as String else null,
                    letterSpacing = row.optionalFloat("letterSpacing")?.coerceIn(PlayerTile.MIN_LETTER_SPACING, PlayerTile.MAX_LETTER_SPACING),
                    textShadow = flag("textShadow"),
                    textOutline = flag("textOutline"),
                    marquee = flag("marquee"),
                    curveAngle = row.optionalFloat("curveAngle")?.coerceIn(PlayerTile.MIN_CURVE_ANGLE, PlayerTile.MAX_CURVE_ANGLE),
                    curveRadius = row.optionalFloat("curveRadius")?.coerceIn(PlayerTile.MIN_CURVE_RADIUS, PlayerTile.MAX_CURVE_RADIUS),
                    cornerRadius = if (row.has("cornerRadius")) row.integer("cornerRadius") else null,
                    backgroundTint = if (row.has("backgroundTint")) row.get("backgroundTint") as String else null,
                    backgroundOpacity = if (row.has("backgroundOpacity")) row.integer("backgroundOpacity") else null,
                    borderHalfSteps = row.borderHalfSteps(version),
                    zIndex = if (row.has("zIndex")) row.integer("zIndex") else null,
                    visibility = if (row.has("visibility")) row.get("visibility") as String else null,
                    keyArt = if (row.has("keyArt")) row.get("keyArt") as String else null,
                    typeArt = if (row.has("typeArt")) row.get("typeArt") as String else null,
                    rim = if (row.has("rim")) row.get("rim") as String else null)
            }
            val canUpgrade = importWeb && version == 3 &&
                tiles.none { it.keyArt != null || it.typeArt != null || it.rim != null || it.appearance.customKey }
            require(canUpgrade || (version == 6) == (studio != LayoutStudio() || tiles.any { it.usesStudio }))
            require(version >= 5 || (version == 4) == tiles.any { it.field.ambient })
            checked(tiles, backgroundTreatment, backdropDim, backdropBlur, skin, studio)
        }.getOrNull()

        private fun checked(
            tiles: List<PlayerTile>,
            backgroundTreatment: String? = null,
            backdropDim: Int? = null,
            backdropBlur: Int? = null,
            skin: PlayerSkin? = null,
            studio: LayoutStudio = LayoutStudio()
        ): PlayerGrid {
            require(studio.valid(tiles))
            require(tiles.isNotEmpty() && tiles.all { it.valid } && tiles.distinctBy { it.id }.size == tiles.size)
            require(backgroundTreatment == null || backgroundTreatment in backgrounds)
            require(backdropDim == null || backdropDim in 0..100)
            require(backdropBlur == null || backdropBlur in 0..100)
            return PlayerGrid(tiles, backgroundTreatment, backdropDim, backdropBlur, skin, studio).also { grid -> require(tiles.all(grid::accepts)) }
        }

        fun fireplace(wide: Boolean): PlayerGrid = checked(buildList {
            add(PlayerTile(PlayerField.Fireplace, 0, 0, 30, 40))
            add(PlayerTile(PlayerField.Clock, if (wide) 19 else 10, if (wide) 8 else 5, if (wide) 4 else 10, 6, clockFace = ClockFace.Serif))
            add(PlayerTile(PlayerField.Close, 1, 1, 4, 5))
            add(PlayerTile(PlayerField.Output, 25, 1, 4, 5))
            add(PlayerTile(PlayerField.Title, if (wide) 7 else 2, if (wide) 8 else 25, if (wide) 12 else 26, if (wide) 3 else 4))
            add(PlayerTile(PlayerField.Artist, if (wide) 7 else 2, if (wide) 11 else 29, if (wide) 12 else 26, 3))
            val x = if (wide) 9 else 1
            val step = if (wide) 3 else 7
            val y = if (wide) 33 else 32
            add(PlayerTile(PlayerField.Transport, x, y, step * 3, if (wide) 5 else 6))
            add(PlayerTile(PlayerField.More, x + step * 3, y, step, if (wide) 5 else 6))
        }.map { if (it.field.button) it.copy(buttonStyle = DeckKeyStyle.GlassRound, buttonFinish = DeckKeyFinish.Black) else it
        })

        internal fun skinTemplate(wide: Boolean, design: PlayerSkin): PlayerGrid {
            val layout = studio(wide)
            return checked(layout.tiles.map { tile ->
                when {
                    tile.field == PlayerField.Artwork -> tile.copy(artwork = GridArtwork(style = "cover"), playerFinish = null)
                    tile.field == PlayerField.Favorite -> tile.copy(x = tile.x - 1)
                    tile.field in listOf(PlayerField.Title, PlayerField.Artist) -> tile.copy(w = tile.w - 1)
                    tile.field.skinLayer == "controls" -> tile.copy(buttonStyle = null, buttonFinish = null).let {
                        when {
                            wide -> it
                            it.field == PlayerField.Previous -> it.copy(x = 4, w = 7)
                            it.field == PlayerField.Next -> it.copy(x = 19, w = 7)
                            else -> it.copy(x = 11, w = 8)
                        }
                    }
                    !wide && tile.field == PlayerField.Shuffle -> tile.copy(w = 4)
                    !wide && tile.field == PlayerField.Repeat -> tile.copy(x = 26, w = 4)
                    else -> tile
                }
            }, skin = design)
        }

        fun studio(wide: Boolean): PlayerGrid = checked(buildList {
            val x = if (wide) 16 else 0
            val w = 30 - x
            val y = if (wide) 13 else 21
            add(PlayerTile(PlayerField.Artwork, 0, 0, if (wide) 16 else 30, if (wide) 40 else y,
                playerFinish = PlayerFinish.Walnut,
                artwork = GridArtwork(style = "turntable", deckDesign = "classic", finish = "walnut")))
            if (wide) add(PlayerTile(PlayerField.QueuePanel, x, 0, w, y))
            val line = if (wide) 4 else 2
            add(PlayerTile(PlayerField.Title, x + 1, y, w - 5, line, infoStyle = InfoStyle.Sleeve,
                appearance = TileAppearance(textSize = "large")))
            add(PlayerTile(PlayerField.Artist, x + 1, y + line, w - 5, line))
            add(PlayerTile(PlayerField.Favorite, x + w - 4, y, 4, line * 2))
            val top = if (wide) 26 else 29
            add(PlayerTile(PlayerField.Timeline, x + 1, y + line * 2, w - 2, top - y - line * 2))
            fun row(fields: List<PlayerField>, start: Int, end: Int) {
                fields.forEachIndexed { i, field ->
                    val left = i * w / fields.size
                    add(PlayerTile(field, x + left, start, (i + 1) * w / fields.size - left, end - start,
                        padding = if (field == PlayerField.Previous || field == PlayerField.Next) 5 else 0,
                        lyricsMode = if (field == PlayerField.Lyrics) LyricsMode.Sheet else null))
                }
            }
            val tools = if (wide) 34 else 35
            row(listOf(PlayerField.Shuffle, PlayerField.Previous, PlayerField.Toggle, PlayerField.Next, PlayerField.Repeat), top, tools)
            row(listOf(PlayerField.Playlist, PlayerField.Lyrics, PlayerField.Output, PlayerField.Queue, PlayerField.More), tools, 40)
        }).skin(keys = DeckKeyFinish.Silver, shape = DeckKeyStyle.Round)

        // Same 16 editable cells as the Community walnut layout. These are
        // template choices only. Decoded grids keep their own coverage and keys.
        fun classicRecord(wide: Boolean): PlayerGrid = checked(deck(wide, MediaPreset.Turntable).tiles.map { tile ->
            when (tile.field) {
                PlayerField.Artwork -> tile.copy(artwork = tile.artwork.copy(deckDesign = "classic",
                    armDesign = "classic", recordCoverage = "full"))
                PlayerField.Title, PlayerField.Artist -> tile.copy(infoStyle = InfoStyle.Plain)
                PlayerField.Rating -> tile.copy(iconSize = 20)
                PlayerField.Previous, PlayerField.Toggle, PlayerField.Next -> tile.copy(buttonStyle = DeckKeyStyle.Push)
                else -> tile
            }
        })

        fun record(wide: Boolean, halo: Boolean): PlayerGrid = checked(buildList {
            val design = GridArtwork(style = "turntable", behind = true, deckDesign = if (halo) "halo" else "classic")
            add(PlayerTile(PlayerField.Artwork, 0, 0, if (wide) 16 else 30, if (wide) 40 else 28,
                playerFinish = if (halo) PlayerFinish.Graphite else PlayerFinish.Walnut, artwork = design))
            val x = if (wide) 16 else 0
            val w = 30 - x
            val y = if (wide) 23 else 28
            fun keys(fields: List<PlayerField>, top: Int, height: Int) {
                fields.forEachIndexed { i, field ->
                    val start = i * w / fields.size
                    val transport = field == PlayerField.Previous || field == PlayerField.Toggle || field == PlayerField.Next
                    add(PlayerTile(field, x + start, top, (i + 1) * w / fields.size - start, height,
                        lyricsMode = if (field == PlayerField.Lyrics && !wide) LyricsMode.Sheet else null,
                        buttonStyle = if (!transport) null else if (halo) DeckKeyStyle.Glass else DeckKeyStyle.GlassRound,
                        buttonFinish = if (field == PlayerField.Toggle && !halo) DeckKeyFinish.Gold else null))
                }
            }
            keys(listOf(PlayerField.Close, PlayerField.Favorite, PlayerField.Lyrics, PlayerField.Queue,
                PlayerField.Output, PlayerField.More), 0, if (wide) 6 else 4)
            if (wide) add(PlayerTile(PlayerField.QueuePanel, x, 6, w, 17))
            val left = if (wide) 4 else 9
            val rows = if (wide) 3 else 2
            add(PlayerTile(PlayerField.Volume, x, y, left, rows * 2, rotary = !halo))
            val lettering = if (halo) InfoStyle.Engraved else InfoStyle.Sleeve
            add(PlayerTile(PlayerField.Title, x + left, y, w - left, rows, align = TileAlign.End, infoStyle = lettering))
            add(PlayerTile(PlayerField.Artist, x + left, y + rows, w - left, rows, align = TileAlign.End, infoStyle = lettering))
            add(PlayerTile(PlayerField.Timeline, x, y + 2 * rows, w, if (wide) 5 else 3,
                timeline = TimelineOptions(if (halo) SeekStyle.Fader else SeekStyle.Glow)))
            keys(listOf(PlayerField.Shuffle, PlayerField.Previous, PlayerField.Toggle, PlayerField.Next,
                PlayerField.Repeat), if (wide) 34 else 35, if (wide) 6 else 5)
        })

        fun deck(wide: Boolean, disc: Boolean) = deck(wide, if (disc) MediaPreset.Disc else MediaPreset.Portable)

        // Preserve the 1.8 geometry independently of changes to the native Starter and record layouts.
        // Only a new preset selection uses these defaults. Saved grids keep their original tiles.
        fun deck(wide: Boolean, preset: MediaPreset): PlayerGrid {
            val tape = preset.design.style == "cassette"
            val cd = preset.design.style == "cd"
            val disc = preset == MediaPreset.Disc
            val halo = preset == MediaPreset.Halo
            val record = preset == MediaPreset.Turntable
            val customPortrait = !wide && !record && preset != MediaPreset.Cassette
            val transport = when {
                tape -> DeckKeyStyle.Piano
                disc -> DeckKeyStyle.Recessed
                cd -> DeckKeyStyle.Keycap
                halo -> DeckKeyStyle.Glass
                else -> DeckKeyStyle.GlassRound
            }
            val finish = when {
                tape -> DeckKeyFinish.PianoBlack
                halo || disc -> DeckKeyFinish.Black
                else -> DeckKeyFinish.Silver
            }
            val accent = when (preset) {
                MediaPreset.Portable -> "#c76722"
                MediaPreset.Recorder -> "#a32d25"
                MediaPreset.Cassette, MediaPreset.Pocket -> "#247976"
                MediaPreset.Studio -> "#335b70"
                MediaPreset.Clear -> "#9a4c35"
                else -> null
            }
            val seek = when {
                disc -> SeekStyle.Lcd
                tape || cd -> SeekStyle.Meter
                record -> SeekStyle.Glow
                else -> SeekStyle.Fader
            }
            val tiles = mutableListOf<PlayerTile>()
            fun place(field: PlayerField, x: Int, y: Int, w: Int, h: Int) {
                val tile = PlayerTile(field, x, y, w, h)
                tiles += when (field) {
                    PlayerField.Artwork -> tile.copy(playerFinish = preset.finish, artwork = preset.design)
                    PlayerField.Volume -> tile.copy(rotary = !customPortrait)
                    PlayerField.Shuffle, PlayerField.Repeat -> tile.copy(iconSize = 22)
                    PlayerField.Rating -> tile.copy(iconSize = 24)
                    PlayerField.Previous, PlayerField.Toggle, PlayerField.Next -> {
                        val toggle = field == PlayerField.Toggle
                        val text = if (!customPortrait || halo || disc) null else when (field) {
                            PlayerField.Previous -> "PREV"
                            PlayerField.Next -> "NEXT"
                            else -> "PLAY / PAUSE"
                        }
                        val size = if (toggle) (if (wide) 34 else 42) else (if (wide) 26 else 28)
                        tile.copy(buttonStyle = transport, buttonFinish = finish, playIcon = toggle, iconSize = size,
                            appearance = TileAppearance(
                                buttonColor = accent.takeIf { toggle }, buttonIconColor = if (toggle && cd) "#fff2d9" else null,
                                buttonOrientation = if (!customPortrait) null else if (halo || disc) "horizontal" else "vertical",
                                iconMode = if (customPortrait) "fill" else null, showLabel = text?.let { true }, labelName = text))
                    }
                    PlayerField.Timeline -> {
                        val times = disc.takeIf { customPortrait && cd }
                        tile.copy(timeline = TimelineOptions(seek, showElapsed = times, showDuration = times),
                            appearance = TileAppearance(faderOpacity = if (halo) 0 else null))
                    }
                    PlayerField.Title, PlayerField.Artist -> {
                        val title = field == PlayerField.Title
                        val style = if (record || disc) InfoStyle.Sleeve else if (cd) InfoStyle.Label else InfoStyle.Engraved
                        tile.copy(infoStyle = style, align = if (customPortrait && halo) TileAlign.End else TileAlign.Start,
                            appearance = TileAppearance(textSize = if (record || customPortrait && cd && !title) "small" else null,
                                vAlign = if (customPortrait && cd && title) "end" else null))
                    }
                    PlayerField.Elapsed -> tile.copy(infoStyle = InfoStyle.Display)
                    else -> tile
                }
            }

            if (wide) place(PlayerField.Close, 1, 0, 2, 5)
            when {
                !record -> place(PlayerField.Artwork, 0, 0, 30, 40)
                wide -> place(PlayerField.Artwork, 3, 1, 13, 21)
                else -> place(PlayerField.Artwork, 0, 0, 30, 22)
            }
            when {
                wide -> {
                    if (!tape) {
                        place(PlayerField.Title, 1, 22, 13, 3)
                        place(PlayerField.Artist, 1, 25, 13, 3)
                    }
                    place(PlayerField.Favorite, 14, 22, 3, 5)
                    place(PlayerField.Timeline, 1, 28, 16, 4)
                    place(PlayerField.Repeat, 1, 32, 3, 4)
                    place(PlayerField.Previous, 4, 32, 3, 4)
                    place(PlayerField.Toggle, 7, 32, 4, 4)
                    place(PlayerField.Next, 11, 32, 3, 4)
                    place(PlayerField.Shuffle, 14, 32, 3, 4)
                    place(PlayerField.Lyrics, 1, 36, 4, 4)
                    place(PlayerField.Output, 5, 36, 4, 4)
                    place(PlayerField.Queue, 9, 36, 4, 4)
                    place(PlayerField.More, 13, 36, 4, 4)
                    place(PlayerField.QueuePanel, 18, 1, 11, 38)
                    if (record) place(PlayerField.Volume, 12, 18, 4, 4)
                    else place(PlayerField.Volume, 16, 7, 2, 5)
                }
                !customPortrait -> {
                    if (!tape) {
                        place(PlayerField.Title, 2, 22, 19, 2)
                        place(PlayerField.Artist, 2, 24, 19, 2)
                    }
                    place(PlayerField.Favorite, 21, 22, 4, 3)
                    place(PlayerField.More, 25, 22, 4, 3)
                    place(PlayerField.Timeline, 2, 26, 26, 3)
                    place(PlayerField.Rating, 6, 29, 18, 2)
                    place(PlayerField.Repeat, 0, 31, 6, 5)
                    place(PlayerField.Previous, 6, 31, 6, 5)
                    place(PlayerField.Toggle, 12, 31, 6, 5)
                    place(PlayerField.Next, 18, 31, 6, 5)
                    place(PlayerField.Shuffle, 24, 31, 6, 5)
                    place(PlayerField.Lyrics, 3, 36, 8, 4)
                    place(PlayerField.Output, 11, 36, 8, 4)
                    place(PlayerField.Queue, 19, 36, 8, 4)
                    if (record) place(PlayerField.Volume, 26, 18, 4, 4)
                    else place(PlayerField.Volume, 24, 1, 5, 5)
                }
                tape -> {
                    place(PlayerField.Close, 1, 0, 4, 4)
                    place(PlayerField.Favorite, 26, 0, 4, 4)
                    place(PlayerField.Toggle, 23, 5, 6, 6)
                    place(PlayerField.Previous, 23, 12, 6, 5)
                    place(PlayerField.Next, 23, 18, 6, 5)
                    place(PlayerField.Queue, 23, 24, 6, 5)
                    place(PlayerField.Timeline, 2, 30, 26, 4)
                    place(PlayerField.Volume, 2, 35, 9, 4)
                    place(PlayerField.Repeat, 11, 35, 4, 4)
                    place(PlayerField.Shuffle, 15, 35, 4, 4)
                    place(PlayerField.Output, 19, 35, 4, 4)
                    place(PlayerField.Lyrics, 23, 35, 3, 4)
                    place(PlayerField.More, 26, 35, 4, 4)
                }
                disc -> {
                    place(PlayerField.Close, 1, 0, 4, 4)
                    place(PlayerField.Output, 25, 0, 4, 4)
                    place(PlayerField.More, 25, 4, 4, 4)
                    place(PlayerField.Previous, 4, 23, 6, 5)
                    place(PlayerField.Toggle, 12, 23, 6, 5)
                    place(PlayerField.Next, 20, 23, 6, 5)
                    place(PlayerField.Title, 3, 28, 24, 2)
                    place(PlayerField.Artist, 3, 30, 24, 2)
                    place(PlayerField.Timeline, 3, 32, 24, 3)
                    place(PlayerField.Volume, 2, 35, 9, 4)
                    place(PlayerField.Repeat, 11, 35, 3, 4)
                    place(PlayerField.Shuffle, 14, 35, 3, 4)
                    place(PlayerField.Lyrics, 17, 35, 3, 4)
                    place(PlayerField.Queue, 20, 35, 3, 4)
                    place(PlayerField.Favorite, 23, 35, 4, 4)
                }
                cd -> {
                    place(PlayerField.Close, 1, 0, 4, 4)
                    place(PlayerField.Volume, 8, 0, 13, 4)
                    place(PlayerField.Output, 25, 0, 4, 4)
                    place(PlayerField.Title, 3, 24, 18, 2)
                    place(PlayerField.Artist, 3, 26, 18, 2)
                    place(PlayerField.Elapsed, 22, 24, 6, 4)
                    place(PlayerField.Timeline, 3, 28, 24, 3)
                    place(PlayerField.Previous, 3, 31, 7, 6)
                    place(PlayerField.Toggle, 11, 31, 8, 6)
                    place(PlayerField.Next, 20, 31, 7, 6)
                    place(PlayerField.Repeat, 2, 37, 4, 3)
                    place(PlayerField.Shuffle, 6, 37, 4, 3)
                    place(PlayerField.Favorite, 10, 37, 4, 3)
                    place(PlayerField.Lyrics, 14, 37, 4, 3)
                    place(PlayerField.Queue, 18, 37, 4, 3)
                    place(PlayerField.More, 22, 37, 5, 3)
                }
                else -> {
                    place(PlayerField.Close, 1, 0, 4, 4)
                    place(PlayerField.Lyrics, 13, 0, 4, 4)
                    place(PlayerField.Queue, 17, 0, 4, 4)
                    place(PlayerField.Output, 21, 0, 4, 4)
                    place(PlayerField.More, 25, 0, 4, 4)
                    place(PlayerField.Volume, 2, 28, 8, 4)
                    place(PlayerField.Title, 11, 28, 17, 2)
                    place(PlayerField.Artist, 11, 30, 17, 2)
                    place(PlayerField.Timeline, 2, 32, 26, 3)
                    place(PlayerField.Shuffle, 1, 35, 5, 5)
                    place(PlayerField.Previous, 7, 35, 5, 5)
                    place(PlayerField.Toggle, 13, 35, 6, 5)
                    place(PlayerField.Next, 20, 35, 5, 5)
                    place(PlayerField.Repeat, 25, 35, 5, 5)
                }
            }
            return checked(tiles)
        }

        fun dials(wide: Boolean): PlayerGrid = checked(buildList {
            val left = if (wide) 15 else 0
            val width = if (wide) 15 else 30
            val top = if (wide) 0 else 18
            add(PlayerTile(PlayerField.Artwork, 0, if (wide) 0 else 4, if (wide) 14 else 30, if (wide) 27 else 14))
            add(PlayerTile(PlayerField.Title, left + 1, top, width - 2, 3))
            add(PlayerTile(PlayerField.Artist, left + 1, top + 3, width - 2, 3))
            val size = if (wide) 7 else 14
            val height = if (wide) 14 else 9
            add(PlayerTile(PlayerField.Seek, left, top + 6, size, height, rotary = true, knobSize = 140))
            add(PlayerTile(PlayerField.Volume, 30 - size, top + 6, size, height, rotary = true,
                knobStyle = "listening-room", knobSize = 140))
            val y = top + 6 + height
            for ((i, field) in listOf(PlayerField.Previous, PlayerField.Toggle, PlayerField.Next).withIndex())
                add(PlayerTile(field, left + i * width / 3, y, width / 3, if (wide) 8 else 7))
            if (wide) add(PlayerTile(PlayerField.QueuePanel, 15, 28, 15, 12))
            val w = if (wide) 7 else 15
            val row = if (wide) 27 else 0
            add(PlayerTile(PlayerField.More, 0, row, w, if (wide) 7 else 4))
            if (wide) {
                add(PlayerTile(PlayerField.Lyrics, w, row, w, 7))
                add(PlayerTile(PlayerField.Repeat, 0, 34, w, 6))
                add(PlayerTile(PlayerField.Shuffle, w, 34, w, 6))
            } else add(PlayerTile(PlayerField.Queue, w, 0, w, 4))
        })

        fun separateKeys(wide: Boolean): PlayerGrid = checked(buildList {
            fun put(field: PlayerField, x: Int, y: Int, w: Int, h: Int) { add(PlayerTile(field, x, y, w, h)) }
            if (wide) {
                put(PlayerField.Artwork, 0, 0, 13, 31)
                put(PlayerField.Title, 0, 31, 13, 5)
                put(PlayerField.Artist, 0, 36, 13, 4)
                put(PlayerField.QueuePanel, 14, 0, 16, 20)
                put(PlayerField.Seek, 14, 20, 16, 6)
            } else {
                put(PlayerField.Artwork, 0, 0, 30, 20)
                put(PlayerField.Title, 1, 20, 28, 3)
                put(PlayerField.Artist, 1, 23, 28, 2)
                put(PlayerField.Seek, 1, 25, 28, 4)
            }
            val x = if (wide) 14 else 1
            val w = if (wide) 4 else 7
            listOf(PlayerField.Previous, PlayerField.Play, PlayerField.Pause, PlayerField.Next).forEachIndexed { i, key ->
                put(key, x + i*w, if (wide) 26 else 29, w, if (wide) 7 else 6)
            }
            listOf(PlayerField.TrackRadio, PlayerField.Lyrics, if (wide) PlayerField.Shuffle else PlayerField.Queue,
                PlayerField.More).forEachIndexed { i, key ->
                put(key, x + i*w, if (wide) 33 else 35, w, if (wide) 7 else 5)
            }
        })

        fun starter(wide: Boolean, focus: Boolean = false): PlayerGrid = checked(buildList {
            fun put(field: PlayerField, x: Int, y: Int, w: Int, h: Int) { add(PlayerTile(field, x, y, w, h)) }
            if (wide) {
                put(PlayerField.Artwork, 0, 0, 14, 24)
                put(PlayerField.Title, 0, 24, 14, 4)
                put(PlayerField.Artist, 0, 28, 14, 3)
                put(PlayerField.Timeline, 0, 31, 14, 4)
                put(PlayerField.Previous, 1, 35, 4, 5)
                put(PlayerField.Toggle, 5, 35, 4, 5)
                put(PlayerField.Next, 9, 35, 4, 5)
                put(PlayerField.QueuePanel, 15, 0, 15, if (focus) 34 else 28)
                if (!focus) {
                    put(PlayerField.Shuffle, 15, 28, 5, 6)
                    put(PlayerField.Repeat, 20, 28, 5, 6)
                    put(PlayerField.Rating, 25, 28, 5, 6)
                }
                put(PlayerField.Lyrics, 15, 34, 5, 6)
                put(PlayerField.Levels, 20, 34, 5, 6)
                put(PlayerField.More, 25, 34, 5, 6)
            } else {
                put(PlayerField.Artwork, 0, 0, 30, if (focus) 24 else 20)
                val y = if (focus) 24 else 20
                put(PlayerField.Title, 1, y, if (focus) 22 else 21, 2)
                put(PlayerField.Artist, 1, y + 2, if (focus) 22 else 21, 2)
                put(PlayerField.Timeline, 1, y + 4, 28, 3)
                if (focus) {
                    put(PlayerField.More, 23, y, 6, 4)
                    put(PlayerField.Previous, 6, 31, 6, 5)
                    put(PlayerField.Toggle, 12, 31, 6, 5)
                    put(PlayerField.Next, 18, 31, 6, 5)
                    put(PlayerField.Lyrics, 0, 36, 15, 4)
                    put(PlayerField.Queue, 15, 36, 15, 4)
                } else {
                    put(PlayerField.Favorite, 22, y, 4, 4)
                    put(PlayerField.More, 26, y, 4, 4)
                    put(PlayerField.Rating, 4, 27, 22, 4)
                    put(PlayerField.Repeat, 0, 31, 6, 5)
                    put(PlayerField.Previous, 6, 31, 6, 5)
                    put(PlayerField.Toggle, 12, 31, 6, 5)
                    put(PlayerField.Next, 18, 31, 6, 5)
                    put(PlayerField.Shuffle, 24, 31, 6, 5)
                    put(PlayerField.Lyrics, 2, 36, 6, 4)
                    put(PlayerField.Output, 12, 36, 6, 4)
                    put(PlayerField.Queue, 22, 36, 6, 4)
                }
            }
        })

        fun tabletLandscape(): PlayerGrid = checked(
            tiles = buildList {
                add(PlayerTile(PlayerField.Artwork, 1, 3, 12, 34, padding = 2, cornerRadius = 18))
                add(PlayerTile(
                    PlayerField.Title, 14, 2, 15, 4, maxLines = 2,
                    appearance = TileAppearance(textSize = "large"),
                    fontWeight = TileFontWeight.Bold.key, marquee = true
                ))
                add(PlayerTile(
                    PlayerField.Artist, 14, 6, 15, 2, maxLines = 1,
                    fontWeight = TileFontWeight.Medium.key
                ))
                add(PlayerTile(
                    PlayerField.Album, 14, 8, 15, 2, maxLines = 1,
                    appearance = TileAppearance(textSize = "small")
                ))
                add(PlayerTile(
                    PlayerField.Timeline, 14, 10, 15, 5,
                    timeline = TimelineOptions(SeekStyle.Waveform)
                ))
                add(PlayerTile(PlayerField.Shuffle, 14, 15, 3, 5))
                add(PlayerTile(PlayerField.Previous, 17, 15, 3, 5))
                add(PlayerTile(PlayerField.Toggle, 20, 15, 3, 5, iconSize = 34))
                add(PlayerTile(PlayerField.Next, 23, 15, 3, 5))
                add(PlayerTile(PlayerField.Repeat, 26, 15, 3, 5))
                add(PlayerTile(PlayerField.Favorite, 14, 20, 3, 4))
                add(PlayerTile(PlayerField.Lyrics, 17, 20, 3, 4))
                add(PlayerTile(PlayerField.Queue, 20, 20, 3, 4))
                add(PlayerTile(PlayerField.Output, 23, 20, 3, 4))
                add(PlayerTile(PlayerField.More, 26, 20, 3, 4))
                add(PlayerTile(PlayerField.QueuePanel, 14, 25, 15, 14))
            },
            backgroundTreatment = GridBackground.AlbumGradient.key
        )

        fun tabletPortrait(): PlayerGrid = checked(buildList {
            add(PlayerTile(PlayerField.Artwork, 5, 1, 20, 19, padding = 2, cornerRadius = 18))
            add(PlayerTile(
                PlayerField.Title, 3, 21, 24, 3, align = TileAlign.Center, maxLines = 2,
                appearance = TileAppearance(textSize = "large"),
                fontWeight = TileFontWeight.Bold.key, marquee = true
            ))
            add(PlayerTile(
                PlayerField.Artist, 3, 24, 24, 2, align = TileAlign.Center, maxLines = 1,
                fontWeight = TileFontWeight.Medium.key
            ))
            add(PlayerTile(
                PlayerField.Album, 3, 26, 24, 2, align = TileAlign.Center, maxLines = 1,
                appearance = TileAppearance(textSize = "small")
            ))
            add(PlayerTile(
                PlayerField.Timeline, 2, 28, 26, 4,
                timeline = TimelineOptions(SeekStyle.Waveform)
            ))
            add(PlayerTile(PlayerField.Shuffle, 4, 32, 4, 4))
            add(PlayerTile(PlayerField.Previous, 8, 32, 4, 4))
            add(PlayerTile(PlayerField.Toggle, 12, 32, 6, 4, iconSize = 34))
            add(PlayerTile(PlayerField.Next, 18, 32, 4, 4))
            add(PlayerTile(PlayerField.Repeat, 22, 32, 4, 4))
            add(PlayerTile(PlayerField.Favorite, 3, 36, 4, 4))
            add(PlayerTile(PlayerField.Lyrics, 8, 36, 4, 4))
            add(PlayerTile(PlayerField.Queue, 13, 36, 4, 4))
            add(PlayerTile(PlayerField.Output, 18, 36, 4, 4))
            add(PlayerTile(PlayerField.More, 23, 36, 4, 4))
        })

        fun tvStarter(): PlayerGrid = checked(buildList {
            add(PlayerTile(PlayerField.Artwork, 1, 2, 12, 36, padding = 2, cornerRadius = 18))
            add(PlayerTile(
                PlayerField.Title, 14, 3, 15, 5, maxLines = 2,
                appearance = TileAppearance(textSize = "large"),
                fontWeight = TileFontWeight.Bold.key, marquee = true
            ))
            add(PlayerTile(
                PlayerField.Artist, 14, 9, 15, 3, maxLines = 1,
                infoStyle = InfoStyle.Engraved,
                fontWeight = TileFontWeight.Medium.key
            ))
            add(PlayerTile(PlayerField.Album, 14, 12, 15, 3, maxLines = 1))
            add(PlayerTile(PlayerField.Timeline, 14, 16, 15, 5))
            add(PlayerTile(PlayerField.Previous, 14, 22, 5, 6))
            add(PlayerTile(PlayerField.Toggle, 19, 22, 5, 6, iconSize = 34))
            add(PlayerTile(PlayerField.Next, 24, 22, 5, 6))
            add(PlayerTile(PlayerField.Lyrics, 14, 30, 3, 5))
            add(PlayerTile(PlayerField.Queue, 17, 30, 3, 5))
            add(PlayerTile(PlayerField.Favorite, 20, 30, 3, 5))
            add(PlayerTile(PlayerField.Quality, 23, 30, 3, 5))
            add(PlayerTile(PlayerField.More, 26, 30, 3, 5))
        })

        fun tv(): PlayerGrid = tvStarter()

        fun starter(target: LayoutTarget, focus: Boolean = false): PlayerGrid = when (target) {
            LayoutTarget.TabletLandscape -> if (focus) starter(true, focus = true) else tabletLandscape()
            LayoutTarget.TabletPortrait -> if (focus) starter(false, focus = true) else tabletPortrait()
            LayoutTarget.TV -> if (focus) starter(true, focus = true) else tvStarter()
            else -> starter(target.wide, focus)
        }

        fun defaultFor(target: LayoutTarget, bar: TimelineOptions = TimelineOptions()): PlayerGrid {
            val grid = starter(target)
            if (bar == TimelineOptions() && (target == LayoutTarget.TabletLandscape || target == LayoutTarget.TabletPortrait)) {
                return grid
            }
            val tile = grid.item(PlayerField.Timeline) ?: return grid
            return grid.placing(tile.copy(timeline = bar)) ?: grid
        }

        fun defaultGrid(
            target: LayoutTarget,
            grids: Map<LayoutTarget, PlayerGrid>,
            bar: TimelineOptions = TimelineOptions()
        ): PlayerGrid {
            target.resolve(grids)?.let { return it }
            return defaultFor(target, bar)
        }
    }
}

/** Breakpoints, rail dimensions, and adaptive grid column helpers for tablet and large-screen layouts. */
data class AdaptiveLayoutMetrics(
    val widthDp: Float,
    val heightDp: Float,
    val television: Boolean = false,
    val sidebarExpandedPreference: Boolean? = null,
) {
    val isLandscape: Boolean get() = widthDp > heightDp
    val isTabletLayout: Boolean get() = !television && widthDp >= TABLET_MIN_WIDTH_DP
    val isTablet: Boolean get() = isTabletLayout
    val hasSplitPlayerPanel: Boolean
        get() = isTabletLayout && isLandscape && widthDp >= SPLIT_PANEL_MIN_WIDTH_DP && heightDp >= SPLIT_PANEL_MIN_HEIGHT_DP
    val defaultSidebarExpanded: Boolean
        get() = isTabletLayout && widthDp >= EXPANDED_SIDEBAR_MIN_WIDTH_DP
    val isSidebarExpanded: Boolean
        get() = isTabletLayout && (sidebarExpandedPreference ?: defaultSidebarExpanded)
    val gridColumns: Int
        get() = when {
            television -> TV_GRID_COLUMNS
            widthDp >= FIVE_COLUMN_MIN_WIDTH_DP -> 5
            widthDp >= FOUR_COLUMN_MIN_WIDTH_DP -> 4
            widthDp >= TABLET_MIN_WIDTH_DP -> 3
            else -> 2
        }

    fun railWidthDp(expanded: Boolean = isSidebarExpanded): Float =
        if (!isTabletLayout) 0f else if (expanded) EXPANDED_RAIL_WIDTH_DP else COMPACT_RAIL_WIDTH_DP

    fun effectiveGridColumns(savedColumns: Int): Int =
        if (!isTabletLayout) savedColumns else maxOf(savedColumns, gridColumns).coerceIn(3, 5)

    fun adaptShelfDisplay(display: ShelfDisplay): ShelfDisplay =
        if (!isTabletLayout || !display.grid) display
        else display.copy(columns = effectiveGridColumns(display.columns))

    fun withSidebarExpanded(expanded: Boolean?): AdaptiveLayoutMetrics =
        copy(sidebarExpandedPreference = expanded)

    companion object {
        const val TABLET_MIN_WIDTH_DP = 760f
        const val EXPANDED_SIDEBAR_MIN_WIDTH_DP = 1024f
        const val SPLIT_PANEL_MIN_WIDTH_DP = 1024f
        const val SPLIT_PANEL_MIN_HEIGHT_DP = 600f
        const val FOUR_COLUMN_MIN_WIDTH_DP = 960f
        const val FIVE_COLUMN_MIN_WIDTH_DP = 1200f
        const val COMPACT_RAIL_WIDTH_DP = 72f
        const val EXPANDED_RAIL_WIDTH_DP = 220f
        const val TV_GRID_COLUMNS = 5
    }
}

/** Keep the selected part with its geometry in memory only. Browsing parts
 * does not create edits or invalidate a pending redo. */
class GridHistory private constructor(
    private val current: Frame, private val past: List<Frame>, private val future: List<Frame>
) {
    private class Frame(val grid: PlayerGrid, id: String) {
        val selection = grid.item(id)?.id ?: grid.tiles.first().id
    }

    constructor(initial: PlayerGrid, selection: String = initial.tiles.first().id) :
        this(Frame(initial, selection), emptyList(), emptyList())

    val grid get() = current.grid
    val selection get() = current.selection
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun select(id: String) = if (id == selection || grid.item(id) == null) this
        else GridHistory(Frame(grid, id), past, future)

    fun edit(next: PlayerGrid, selected: String = selection) = if (next == grid) select(selected)
        else GridHistory(Frame(next, selected), (past + current).takeLast(40), emptyList())

    fun undo() = if (!canUndo) this else GridHistory(past.last(), past.dropLast(1), future + current)
    fun redo() = if (!canRedo) this else GridHistory(future.last(), past + current, future.dropLast(1))
}
