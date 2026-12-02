package com.disnana.manechan.nativeapp.flows

/** Moving one of the displayed categories leaves all other positions in the settings order intact. */
internal fun moveAnalyticsCategory(
    fullOrder: List<String>,
    displayed: List<String>,
    from: Int,
    to: Int,
): List<String> {
    if (from == to) return fullOrder
    val reordered = displayed.toMutableList()
    reordered.add(to, reordered.removeAt(from))
    val displayedSet = displayed.toSet()
    val changes = reordered.iterator()
    return fullOrder.map { if (it in displayedSet) changes.next() else it }
}
