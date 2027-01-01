package com.mediaviewer.domain

/** Home screen sections in the order put by hand (spec §5.2). */
object HomeOrder {
    /** The key of the sections' own order in `home_orders`, next to the order of the items in each. */
    const val SECTIONS_KEY = "sections"

    const val DEVICES = "devices"
    const val LISTENING = "listening"
    const val RECENT_FILES = "recent_files"
    const val RECENT = "recent"
    const val FAVOURITES = "favourites"
    const val STORAGE = "storage"

    /** SSH hosts (Linux, spec §5.2 item 8). */
    const val SSH = "ssh"

    /** Docker containers of this computer and the SSH hosts (Linux, spec §5.2 item 9). */
    const val DOCKER = "docker"

    /** Running EC2 instances of the AWS CLI's profiles (Linux, spec §5.2 item 10). */
    const val INSTANCES = "aws_instances"

    /** S3 buckets of the AWS CLI's profiles, read-only (Linux, spec §5.2 item 10). */
    const val BUCKETS = "aws_buckets"

    /** The home screen's sections in their default order. */
    val SECTIONS = listOf(DEVICES, LISTENING, RECENT_FILES, RECENT, FAVOURITES, STORAGE, SSH, DOCKER, INSTANCES, BUCKETS)

    /** [items] with those in [saved] first, in that order; new ones follow in their own order, gone ones are dropped. */
    fun apply(saved: List<String>?, items: List<String>): List<String> {
        if (saved.isNullOrEmpty()) return items
        val present = items.toHashSet()
        val first = saved.filter { it in present }
        val placed = first.toHashSet()
        return first + items.filter { it !in placed }
    }

    /**
     * [order] with [item] moved to place [to] among the items not in [hidden]; hidden ones keep their
     * place between the shown ones, so showing one again puts it back where it was.
     */
    fun moveShown(order: List<String>, hidden: Set<String>, item: String, to: Int): List<String> {
        val shown = order.filter { it !in hidden && it != item }
        if (item !in order || shown.isEmpty() || to !in 0..shown.size) return order
        val rest = order - item
        // In front of the shown item now at [to], or after the last shown one.
        val at = if (to < shown.size) rest.indexOf(shown[to]) else rest.indexOf(shown.last()) + 1
        return rest.toMutableList().apply { add(at, item) }
    }
}
