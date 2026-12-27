package com.mediaviewer.domain

/** Home screen sections in the order put by hand (spec §5.2). */
object HomeOrder {
    /** [items] with those in [saved] first, in that order; new ones follow in their own order, gone ones are dropped. */
    fun apply(saved: List<String>?, items: List<String>): List<String> {
        if (saved.isNullOrEmpty()) return items
        val present = items.toHashSet()
        val first = saved.filter { it in present }
        val placed = first.toHashSet()
        return first + items.filter { it !in placed }
    }
}
