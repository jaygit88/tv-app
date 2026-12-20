package uk.tvguide

import org.json.JSONObject

/** One app we know how to open, e.g. BBC iPlayer. */
data class Provider(
    val id: String,
    val label: String,
    val packages: List<String>,
    val labelPattern: Regex?,
)

/** A way to play a channel in one provider's app: a live link, or just opening the app. */
data class Target(val providerId: String, val uri: String?)

/** The rules in assets/catalog.json that say which app plays which channel. */
class Catalog(
    val providers: List<Provider>,
    val rules: List<Pair<Regex, List<Target>>>,
    private val fallbackProviders: List<String>,
    private val hide: List<Regex>,
) {
    fun provider(id: String) = providers.firstOrNull { it.id == id }

    fun isHidden(name: String) = hide.any { it.containsMatchIn(name) }

    /** The catalog's targets for a channel, in order, ending with the fallback apps. */
    fun targetsFor(name: String): List<Target> {
        val base = baseName(name)
        val own = rules.firstOrNull { it.first.containsMatchIn(base) }?.second.orEmpty()
        val fallbacks = fallbackProviders
            .filter { id -> own.none { it.providerId == id } }
            .map { Target(it, null) }
        return own + fallbacks
    }

    companion object {
        fun parse(json: String): Catalog {
            val root = JSONObject(json)
            val providers = root.getJSONArray("providers").let { arr ->
                (0 until arr.length()).map { i ->
                    val p = arr.getJSONObject(i)
                    val pk = p.optJSONArray("packages")
                    Provider(
                        id = p.getString("id"),
                        label = p.getString("label"),
                        packages = if (pk == null) emptyList() else (0 until pk.length()).map { pk.getString(it) },
                        labelPattern = p.optString("labelPattern").ifEmpty { null }
                            ?.let { Regex(it, RegexOption.IGNORE_CASE) },
                    )
                }
            }
            val rules = root.getJSONArray("channels").let { arr ->
                (0 until arr.length()).map { i ->
                    val c = arr.getJSONObject(i)
                    val t = c.getJSONArray("targets")
                    Regex(c.getString("match"), RegexOption.IGNORE_CASE) to (0 until t.length()).map { j ->
                        val o = t.getJSONObject(j)
                        Target(o.getString("provider"), o.optString("uri").ifEmpty { null })
                    }
                }
            }
            val fallbacks = root.optJSONArray("fallbackProviders")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val hide = root.optJSONArray("hide")?.let { a ->
                (0 until a.length()).map { Regex(a.getString(it), RegexOption.IGNORE_CASE) }
            }.orEmpty()
            return Catalog(providers, rules, fallbacks, hide)
        }

        /** "BBC ONE Lon HD" -> "BBC ONE Lon". */
        fun baseName(name: String) = name.trim().replace(Regex("\\s*HD$", RegexOption.IGNORE_CASE), "")

        fun isPlusOne(name: String) = Regex("\\+\\s*1\\b").containsMatchIn(name)

        /**
         * A loose key for matching names between Freeview and other apps' channel lists:
         * "BBC One London HD" and "BBC ONE Lon" both become "bbcone".
         */
        fun matchKey(name: String): String {
            var k = baseName(name).lowercase().replace("+1", "plus1").replace(Regex("[^a-z0-9]"), "")
            if (k.startsWith("bbcone") && !k.contains("plus")) k = "bbcone"
            if (k.startsWith("itv1") && !k.contains("plus")) k = "itv1"
            return k
        }
    }
}
