package uk.tvguide

/** Turns raw Freeview listings into the list of channels the guide shows. */
object GuideBuilder {
    fun build(
        listed: List<ListedChannel>,
        catalog: Catalog,
        hidePlusOne: Boolean,
        hiddenKeys: Set<String>,
        onlyPlayable: Boolean,
        favourites: List<String> = emptyList(),
        optionsFor: (ListedChannel) -> List<LaunchOption>,
    ): List<GuideChannel> {
        val favIndex = favourites.withIndex().associate { it.value to it.index }
        val baseNames = listed.map { it.name }.toSet()
        return listed.asSequence()
            .filter { it.programmes.isNotEmpty() }
            .filterNot { catalog.isHidden(it.name) }
            .filterNot { hidePlusOne && Catalog.isPlusOne(it.name) }
            // Freeview lists both "BBC TWO" and "BBC TWO HD"; keep the first (lower channel number).
            .filterNot { isHdDuplicate(it.name, baseNames) }
            .distinctBy { Catalog.matchKey(it.name) }
            .filterNot { Catalog.matchKey(it.name) in hiddenKeys }
            .map {
                val key = Catalog.matchKey(it.name)
                GuideChannel(key, it.name, it.programmes, optionsFor(it), favourite = key in favIndex)
            }
            .filterNot { onlyPlayable && it.options.isEmpty() }
            // Favourites first, in the user's order; the rest keep Freeview's order.
            .sortedBy { favIndex[it.key] ?: Int.MAX_VALUE }
            .toList()
    }

    private fun isHdDuplicate(name: String, all: Set<String>): Boolean {
        if (!name.endsWith("HD", ignoreCase = true)) return false
        val base = Catalog.baseName(name)
        return base != name && all.contains(base)
    }
}
