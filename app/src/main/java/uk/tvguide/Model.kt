package uk.tvguide

/** One programme in the listings. Times are epoch milliseconds. */
data class Programme(
    val title: String,
    val subtitle: String?,
    val start: Long,
    val end: Long,
    /** A link that opens this programme on demand in its app, when the listings give one. */
    val watchUrl: String? = null,
    /** A picture for the programme, when the listings give one. */
    val imageUrl: String? = null,
    /** A longer description (Sky's listings have these; Freeview's don't). */
    val description: String? = null,
) {
    fun isOn(at: Long) = at in start until end
}

/** A channel as listed by Freeview, in Freeview's own channel order. */
data class ListedChannel(
    val serviceId: String,
    val name: String,
    val programmes: List<Programme>,
    /** Set when only one app carries this channel (e.g. NOW); otherwise the catalog decides. */
    val provider: String? = null,
)

/** A channel ready to show in the guide, with the ways we know to play it. */
data class GuideChannel(
    val key: String,
    val name: String,
    val programmes: List<Programme>,
    val options: List<LaunchOption>,
) {
    fun programmeAt(at: Long): Programme? = programmes.firstOrNull { it.isOn(at) }
}
