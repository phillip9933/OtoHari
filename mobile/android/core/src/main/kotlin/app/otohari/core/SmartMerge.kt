package app.otohari.core

import org.json.JSONObject

// Every filtered DN stream is a subsequence of the same explicitly sorted library.
// Match by stable ID, so secondary genre tags work without loading every album.
internal class SmartMerge(rules: SmartRules) {
    private val fields = mutableListOf<Map<String, String>>()
    private val mandatory = mutableSetOf<Int>()
    private var history = false

    private fun index(params: Map<String, String>, required: Boolean): Int {
        val i = fields.indexOf(params).takeIf { it >= 0 } ?: fields.size.also { fields.add(params) }
        if (required) mandatory.add(i)
        return i
    }

    private inner class Node(rule: SmartRules, required: Boolean = false) {
        private val any = rule.any
        private val plans = rule.plans(split = true)
        private val local = plans.firstOrNull { it.hasTests }?.also { if (it.history) history = true }
        private val remote = plans.filterNot { it.hasTests }.map { index(it.params, required && !any) }
        private val excluded = buildList {
            rule.extras[Condition.NotGenre]?.let { add(index(mapOf("genre" to it.trim()), false)) }
            if (Condition.NotFavorite in rule.extras) add(index(mapOf("favorites" to "true"), false))
        }
        // Both thresholds omit unrated tracks on DN. Treat the pair as one predicate even in Match any.
        private val exact = rule.extras[Condition.ExactRating]?.let { value ->
            listOf("at_least", "at_most").map { mode ->
                index(mapOf("rating" to value.toInt().toString(), "rating_mode" to mode), required && !any)
            }
        }
        private val groups: List<Node> = rule.groups.map { Node(it, required && !any) }

        fun matches(flags: BooleanArray, row: JSONObject, stats: JSONObject?, now: Double): Boolean {
            if (local?.matches(row, stats, now) == any) return any
            for (i in remote) if (flags[i] == any) return any
            for (i in excluded) if (flags[i] != any) return any
            if (exact != null && exact.all { flags[it] } == any) return any
            for (child in groups) if (child.matches(flags, row, stats, now) == any) return any
            return !any
        }
    }

    private val root = Node(rules, true)
    private val scope = rules.scope?.params.orEmpty().map { index(mapOf(it.toPair()), true) }
    val flags = BooleanArray(fields.size)
    val main: SmartPlan
    val others: Map<Int, SmartPlan>

    init {
        val sort = rules.filter.sort.key.ifEmpty { "title" }
        val base = mutableMapOf("sort" to sort, "order" to if (rules.filter.descending && rules.filter.sort != TrackSort.Default) "desc" else "asc")
        // Push common AND predicates into every request, except when another rule needs the same key.
        for (i in mandatory) {
            val keys = fields[i].keys
            if (fields.count { it.keys.any(keys::contains) } == 1) {
                base.putAll(fields[i])
                flags[i] = true
            }
        }
        // Every membership stream must remain a subsequence of the same base.
        if (fields.none { "q" in it }) rules.titleCandidate?.let { base["q"] = it }
        main = SmartPlan(base, needsStats = history)
        others = fields.indices.filterNot { flags[it] }.associateWith { SmartPlan(base + fields[it]) }
    }

    fun matches(row: JSONObject, stats: JSONObject?, now: Double) =
        scope.all { flags[it] } && root.matches(flags, row, stats, now)
}
