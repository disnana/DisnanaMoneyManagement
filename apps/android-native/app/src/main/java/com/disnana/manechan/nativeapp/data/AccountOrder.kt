package com.disnana.manechan.nativeapp.data

/** Move an account within its visible section while leaving all other positions untouched. */
internal fun moveAccountInSection(allIds: List<String>, sectionIds: List<String>, from: Int, to: Int): List<String> {
    if (from == to || from !in sectionIds.indices || to !in sectionIds.indices) return allIds
    val visible = sectionIds.toSet()
    require(allIds.filter(visible::contains) == sectionIds)
    val moved = sectionIds.toMutableList()
    moved.add(to, moved.removeAt(from))
    val next = moved.iterator()
    return allIds.map { if (it in visible) next.next() else it }
}
