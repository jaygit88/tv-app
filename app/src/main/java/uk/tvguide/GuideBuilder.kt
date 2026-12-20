package uk.tvguide

/** Turns raw Freeview listings into the list of channels the guide shows. */
object GuideBuilder {
    fun build(
        listed: List<ListedChannel>,
        catalog: Catalog,
        hidePlusOne: Boolean,
        hiddenKeys: Set<String>,
        onlyPlayable: Boolean,
        optionsFor: (ListedChannel) -> List<LaunchOption>,
    ): List<GuideChannel> {
        val baseNames = listed.map { it.name }.toSet()
        return listed.asSequence()
            .filter { it.programmes.isNotEmpty() }
            .filterNot { catalog.isHidden(it.name) }
            .filterNot { hidePlusOne && Catalog.isPlusOne(it.name) }
            // Freeview lists both "BBC TWO" and "BBC TWO HD"; keep the first (lower channel number).
            .filterNot { isHdDuplicate(it.name, baseNames) }
            .distinctBy { Catalog.matchKey(it.name) }
            .filterNot { Catalog.matchKey(it.name) in hiddenKeys }
            .map { GuideChannel(Catalog.matchKey(it.name), it.name, it.programmes, optionsFor(it)) }
            .filterNot { onlyPlayable && it.options.isEmpty() }
            .toList()
    }

    private fun isHdDuplicate(name: String, all: Set<String>): Boolean {
        if (!name.endsWith("HD", ignoreCase = true)) return false
        val base = Catalog.baseName(name)
        return base != name && all.contains(base)
    }
}
