package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** A draft belongs to the session and admin who loaded it. Unknown server keys stay on the wire. */
data class ReleasePreferences(
    internal val scope: Any, internal val owner: String, val editions: Boolean,
    val primaryTypes: List<String> = emptyList(), val secondaryTypes: List<String> = emptyList(),
    val statusOrder: List<String> = emptyList(), val formatOrder: List<String> = emptyList(),
    val countries: List<String> = emptyList(), val avoidTypes: List<String> = emptyList(),
    val date: String = "", val version: String = "", val manageUnconfirmed: Boolean? = null
) {
    companion object {
        val primaryOptions = listOf("album", "ep", "single", "broadcast", "other")
        val secondaryOptions = listOf("studio", "compilation", "soundtrack", "spokenword", "interview",
            "audio drama", "live", "remix", "dj-mix", "mixtape/street", "demo")
        val avoidOptions = listOf("live", "compilation", "remix", "soundtrack", "demo", "dj-mix")
        val statusOptions = listOf("official", "promotion", "bootleg", "pseudo-release", "withdrawn", "cancelled")
        val formatOptions = listOf("digital media", "cd", "vinyl", "cassette", "sacd", "blu-ray", "dvd", "minidisc", "dat", "reel-to-reel")
        val countryOptions = ("XW XE XU AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN " +
            "BO BQ BR BS BT BV BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK " +
            "DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS " +
            "GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP " +
            "KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS " +
            "MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS " +
            "PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC " +
            "TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE " +
            "YT ZA ZM ZW").split(' ')
        val dateOptions = listOf("earliest", "latest", "any")
        val versionOptions = listOf("standard", "deluxe", "any")
    }
}

private fun releasePath(editions: Boolean) = listOf("settings", if (editions) "edition-preferences" else "preferences")

private fun JSONObject.releaseDocument(scope: Any, owner: String, editions: Boolean): ReleasePreferences {
    fun text(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() } ?: throw IOException()
    fun list(key: String): List<String> {
        val values = optJSONArray(key) ?: throw IOException()
        return List(values.length()) {
            (values.opt(it) as? String)?.takeIf(String::isNotBlank) ?: throw IOException()
        }
    }
    if (!editions) return ReleasePreferences(scope, owner, false, list("primary_types"), list("secondary_types"))
    return ReleasePreferences(scope, owner, true, statusOrder = list("status_order"), formatOrder = list("format_order"),
        countries = list("countries"), avoidTypes = list("avoid_types"), date = text("date"), version = text("version"),
        manageUnconfirmed = if (has("manage_unconfirmed")) get("manage_unconfirmed") as? Boolean ?: throw IOException() else null)
}

private suspend fun DroppedNeedle.Session.releaseRow(editions: Boolean): JSONObject? {
    check(!offlineOnly)
    val reply = mutate("GET", releasePath(editions))
    check(!offlineOnly)
    if (reply.status in listOf(404, 405, 501)) return null
    if (reply.status != 200) throw IOException()
    return reply.json()
}

suspend fun DroppedNeedle.Session.releasePreferences(editions: Boolean): ReleasePreferences? {
    val owner = requireServerAdmin()
    return releaseRow(editions)?.releaseDocument(sessionScope, owner, editions)
}

// Merge set toggles as deltas. Independent web edits and the server's order take precedence.
private fun mergeTypes(before: List<String>, draft: List<String>, latest: List<String>, allowed: List<String>): List<String> {
    val old = before.toSet()
    val desired = draft.toSet()
    if (old == desired) return latest
    require(desired.size == draft.size && desired.all { it in old || it in allowed })
    val removed = old - desired
    val added = (desired - old) - latest.toSet()
    return latest.filterNot { it in removed } + added
}

private fun <T> mergePriority(before: T, draft: T, latest: T, valid: (T) -> Boolean): T {
    if (draft == before || draft == latest) return latest
    if (latest != before) throw AnswerChanged()
    require(valid(draft))
    return draft
}

private fun validOrder(order: List<String>) = order.size <= 32 && order.distinct().size == order.size &&
    order.all { it.isNotEmpty() && it == it.trim().lowercase() && it.toByteArray().size <= 64 && it.none(Char::isISOControl) }

private fun ReleasePreferences.merge(draft: ReleasePreferences, latest: ReleasePreferences): ReleasePreferences {
    if (!editions) return latest.copy(
        primaryTypes = mergeTypes(primaryTypes, draft.primaryTypes, latest.primaryTypes, ReleasePreferences.primaryOptions),
        secondaryTypes = mergeTypes(secondaryTypes, draft.secondaryTypes, latest.secondaryTypes, ReleasePreferences.secondaryOptions))
    val avoid = mergeTypes(avoidTypes, draft.avoidTypes, latest.avoidTypes, ReleasePreferences.avoidOptions)
    require(avoid == latest.avoidTypes || validOrder(avoid))
    return latest.copy(
        avoidTypes = avoid,
        statusOrder = mergePriority(statusOrder, draft.statusOrder, latest.statusOrder, ::validOrder),
        formatOrder = mergePriority(formatOrder, draft.formatOrder, latest.formatOrder, ::validOrder),
        countries = mergePriority(countries, draft.countries, latest.countries) { codes ->
            codes.distinct().size == codes.size && codes.all { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
        },
        date = mergePriority(date, draft.date, latest.date) { it in ReleasePreferences.dateOptions },
        version = mergePriority(version, draft.version, latest.version) { it in ReleasePreferences.versionOptions },
        manageUnconfirmed = mergePriority(manageUnconfirmed, draft.manageUnconfirmed, latest.manageUnconfirmed) {
            manageUnconfirmed != null && it != null
        })
}

suspend fun DroppedNeedle.Session.saveReleasePreferences(original: ReleasePreferences, draft: ReleasePreferences): ReleasePreferences {
    if (original.scope !== sessionScope || draft.scope !== sessionScope || draft.owner != original.owner ||
        draft.editions != original.editions || requireServerAdmin() != original.owner) throw AnswerChanged()
    val row = releaseRow(original.editions) ?: throw AnswerChanged()
    val latest = row.releaseDocument(sessionScope, original.owner, original.editions)
    val next = original.merge(draft, latest)
    if (next == latest) return latest
    // Both endpoints replace the entire document. Retain every unrecognized field from the fresh GET.
    if (next.editions) {
        row.put("status_order", JSONArray(next.statusOrder)).put("format_order", JSONArray(next.formatOrder))
            .put("countries", JSONArray(next.countries)).put("avoid_types", JSONArray(next.avoidTypes))
            .put("date", next.date).put("version", next.version)
        next.manageUnconfirmed?.let { row.put("manage_unconfirmed", it) }
    } else {
        row.put("primary_types", JSONArray(next.primaryTypes)).put("secondary_types", JSONArray(next.secondaryTypes))
    }
    if (requireServerAdmin() != original.owner) throw AnswerChanged()
    check(!offlineOnly)
    val reply = mutate("PUT", releasePath(next.editions), row)
    if (reply.status in listOf(409, 412)) throw AnswerChanged()
    if (reply.status != 200) throw IOException()
    val saved = reply.json().releaseDocument(sessionScope, original.owner, next.editions)
    if (saved != next) throw AnswerChanged()
    return saved
}
