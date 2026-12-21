package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

private val citiesPath = listOf("following", "concerts", "cities")
private val cityKeys = setOf("city_name", "latitude", "longitude", "country_code", "radius_km")
private val unsupportedCityStatus = setOf(404, 405, 501)

data class ConcertCity(val name: String, val countryCode: String?, val latitude: Double,
                       val longitude: Double, val radius: Double) {
    init {
        require(name.isNotBlank() && latitude in -90.0..90.0 && longitude in -180.0..180.0 && radius in 1.0..500.0)
    }
    val id get() = (latitude + 0.0) to (longitude + 0.0)
    val label get() = listOfNotNull(name, countryCode?.takeIf { it.isNotBlank() }).joinToString(", ")

    internal fun json() = JSONObject().put("city_name", name).put("country_code", countryCode ?: JSONObject.NULL)
        .put("latitude", latitude).put("longitude", longitude).put("radius_km", radius)
}

class CitySuggestion(val city: ConcertCity, val label: String)

// DN counts Unicode scalar values, including for city names outside the BMP.
fun concertCityQuery(input: String): String? = input.trim().takeIf { it.codePointCount(0, it.length) in 2..100 }

class ConcertPlan private constructor(private val original: List<ConcertCity>, val items: List<ConcertCity>) {
    internal constructor(cities: List<ConcertCity>) : this(cities, cities)
    init { require(items.size <= 50 && items.distinctBy { it.id }.size == items.size) }
    val dirty get() = original != items
    val full get() = items.size >= 50
    fun contains(city: ConcertCity) = items.any { it.id == city.id }
    fun radii(city: ConcertCity) = listOfNotNull(16.0, 32.0, 80.0, 161.0, city.radius,
        original.find { it.id == city.id }?.radius).distinct().sorted()
    fun remove(city: ConcertCity) = ConcertPlan(original, items - city)
    fun resize(city: ConcertCity, km: Double) =
        ConcertPlan(original, items.map { if (it == city) city.copy(radius = km) else it })

    fun add(city: ConcertCity): ConcertPlan {
        if (contains(city) || full) return this
        val position = original.indexOfFirst { it.id == city.id }
        if (position == -1) return ConcertPlan(original, items + city)
        val index = original.take(position).count(::contains)
        return ConcertPlan(original, items.toMutableList().apply { add(index, original[position]) })
    }

    // DN replaces the whole ordered list. Apply only local edits to the latest server order.
    internal fun merge(latest: List<ConcertCity>): List<ConcertCity> {
        val before = original.associateBy { it.id }
        val after = items.associateBy { it.id }
        val merged = latest.associateByTo(linkedMapOf()) { it.id }
        for (id in before.keys + after.keys) {
            val desired = after[id]
            if (before[id] == desired || merged[id] == desired) continue
            if (merged[id] != before[id]) throw AnswerChanged()
            if (desired == null) merged.remove(id) else merged[id] = desired
        }
        if (merged.size > 50) throw AnswerChanged()
        return merged.values.toList()
    }
}

private fun JSONObject.city(search: Boolean): ConcertCity {
    if (!search) require(keys().asSequence().all { it in cityKeys })
    fun number(key: String) = (get(key) as Number).toDouble()
    return ConcertCity(get(if (search) "name" else "city_name") as String,
        if (isNull("country_code")) null else get("country_code") as String,
        number("latitude"), number("longitude"), if (search) 32.0 else number("radius_km"))
}

private fun Reply.cities(): ConcertPlan {
    require(status == 200)
    val rows = json().getJSONArray("items")
    require(rows.length() <= 50)
    return ConcertPlan(List(rows.length()) { rows.getJSONObject(it).city(false) })
}

suspend fun DroppedNeedle.Session.concertCities(): ConcertPlan? {
    val reply = mutate("GET", citiesPath)
    return if (reply.status in unsupportedCityStatus) null else reply.cities()
}

suspend fun DroppedNeedle.Session.searchCities(input: String): List<CitySuggestion> {
    val q = requireNotNull(concertCityQuery(input))
    val reply = mutate("GET", listOf("following", "concerts", "city-search"), query = mapOf("q" to q))
    require(reply.status == 200)
    val rows = reply.json().getJSONArray("items")
    return List(rows.length()) {
        val row = rows.getJSONObject(it)
        val city = row.city(true).let { it.copy(name = it.name.trim()) }
        val parts = listOfNotNull(city.name, row.opt("region") as? String, row.opt("country") as? String ?: city.countryCode)
        CitySuggestion(city, parts.filter { text -> text.isNotBlank() }.joinToString(", "))
    }.distinctBy { it.city.id }
}

suspend fun DroppedNeedle.Session.saveConcertCities(draft: ConcertPlan) {
    if (!draft.dirty) return
    val latest = concertCities()?.items ?: throw AnswerChanged()
    val merged = draft.merge(latest)
    if (merged == latest) return
    val body = JSONObject().put("items", JSONArray(merged.map { it.json() }))
    val reply = mutate("PUT", citiesPath, body)
    if (reply.status == 409 || reply.status == 412) throw AnswerChanged()
    require(reply.cities().items == merged)
}

// Only called from the full lists. Home and Discover share the same read endpoints.
suspend fun DroppedNeedle.Session.markFollowingSeen(section: ExploreSection) {
    val path = when (section) {
        ExploreSection.Concerts -> "concerts"
        ExploreSection.Releases -> "new-releases"
        else -> return
    }
    val reply = mutate("POST", listOf("following", path, "seen"))
    if (reply.status in unsupportedCityStatus) return
    require(reply.status == 200)
    val count = reply.json().get("count")
    require((count is Int && count >= 0) || (count is Long && count >= 0))
}
