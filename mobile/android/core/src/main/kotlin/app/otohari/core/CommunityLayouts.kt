package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

/** A single asset from the latest complete revision. Never borrow a variant from an older revision. */
internal class GalleryAsset private constructor(
    val id: String, val name: String, val author: String, val target: LayoutTarget?, val version: Int,
    val formatVersion: Int, private val path: String, private val size: Int, private val sha: String, val style: String?,
    private val downloads: Long?, val appearance: LayoutAppearance?
) {
    fun checkedText(data: ByteArray): String? = runCatching {
        require(data.size == size)
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        require(digest.joinToString("") { "%02x".format(it) } == sha)
        data.decodeToString(throwOnInvalidSequence = true)
    }.getOrNull()

    val credit get() = "$author · v$version" + when (downloads) {
        null -> ""
        1L -> " · 1 download"
        else -> " · $downloads downloads"
    }

    suspend fun fetch() = fetchGalleryFile(path, size.toLong())

    companion object {
        private val identifier = Regex("[A-Za-z0-9_-]{1,100}")

        private val hash = Regex("[0-9a-f]{64}")

        private fun parse(row: JSONObject, profile: LayoutTarget?): GalleryAsset {
            val id = row.get("id") as String
            require(identifier.matches(id))
            val name = (row.get("name") as String).trim()
            val author = (row.get("author") as String).trim()
            require(listOf(name, author).all { it.length in 1..100 && it.none(Char::isISOControl) })
            val versions = row.getJSONArray("versions")
            val revisions = List(versions.length()) { versions.getJSONObject(it) }
            val numbers = revisions.map { it.get("version") as Int }
            require(numbers.distinct().size == numbers.size && numbers.all { it > 0 })
            val version = requireNotNull(numbers.maxOrNull())
            val revision = revisions[numbers.indexOf(version)]
            val assets = revision.getJSONArray("assets")
            val layouts = mutableMapOf<LayoutTarget, JSONObject>()
            val themes = mutableListOf<JSONObject>()
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                when (asset.optString("role")) {
                    "theme" -> themes.add(asset)
                    "layout" -> if (profile != null) {
                        val device = requireNotNull(LayoutTarget.restore(asset.getString("target")))
                        require(layouts.put(device, asset) == null)
                    }
                }
            }
            val target = profile?.let { if (it in layouts) it else requireNotNull(it.fallback) }
            val asset = if (target != null) layouts.getValue(target) else themes.single().also {
                require(!it.has("target") && !it.has("style"))
            }
            val path = asset.get("url") as String
            val size = asset.get("bytes") as Int
            val sha = asset.get("sha256") as String
            val format = asset.get("formatVersion") as Int
            require(if (profile == null) format == 1 else format == 3 || format == 5 || format == 6)
            val limit = if (profile == null) ThemeDraft.LIMIT * 4 else 65536
            require(size in 1..limit && hash.matches(sha) && galleryURL(path) != null)
            // This total already includes every file, target and revision.
            val downloads = when (val raw = row.opt("downloads")) {
                is Int -> raw.toLong()
                is Long -> raw
                else -> null
            }?.takeIf { it >= 0 }
            return GalleryAsset(id, name, author, target, version, format, path, size, sha, asset.opt("style") as String?, downloads,
                target?.let { LayoutAppearance.selected(revision, layouts.keys, it) })
        }

        internal fun read(data: ByteArray, profile: LayoutTarget?): List<GalleryAsset> {
            require(data.size <= 1048576)
            val catalog = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            require(catalog.get("schemaVersion") == 2)
            val designs = catalog.getJSONArray("designs")
            return (0 until designs.length()).mapNotNull { i ->
                runCatching { parse(designs.getJSONObject(i), profile) }.getOrNull()
            }.distinctBy { it.id }
        }

    }
}

class CommunityLayout private constructor(private val asset: GalleryAsset) {
    val id = asset.id
    val name = asset.name
    val author = asset.author
    val version = asset.version
    val target = requireNotNull(asset.target)

    internal fun verified(data: ByteArray): LayoutChoice? = runCatching {
        val text = asset.checkedText(data) ?: return null
        require(JSONObject(text).get("version") == asset.formatVersion)
        val grid = requireNotNull(PlayerGrid.decode(text))
        require(asset.style == null || asset.style == LayoutCategory.of(grid).title.lowercase())
        LayoutChoice("gallery:$id:$version:" + target.id, name, target, asset.appearance?.apply(grid) ?: grid, asset.credit, true)
    }.getOrNull()

    suspend fun preview(): LayoutChoice? = withContext(Dispatchers.IO) { verified(asset.fetch()) }

    companion object {
        internal fun read(data: ByteArray, profile: LayoutTarget) = GalleryAsset.read(data, profile).map(::CommunityLayout)
        suspend fun list(profile: LayoutTarget) = withContext(Dispatchers.IO) {
            read(fetchGalleryFile("catalog.json", 1048576), profile)
        }
    }
}

class CommunityTheme private constructor(private val asset: GalleryAsset) {
    internal fun verified(data: ByteArray): ThemeCopy? {
        val draft = asset.checkedText(data)?.let(ThemeDraft::read) ?: return null
        return ThemeCopy("gallery:${asset.id}:${asset.version}:theme", asset.name, asset.credit, draft.applied() ?: return null)
    }

    suspend fun preview() = withContext(Dispatchers.IO) { verified(asset.fetch()) }

    companion object {
        internal fun read(data: ByteArray) = GalleryAsset.read(data, null).map(::CommunityTheme)
        suspend fun list() = withContext(Dispatchers.IO) { read(fetchGalleryFile("catalog.json", 1048576)) }
    }
}
