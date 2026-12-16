package com.mediaviewer.domain

/** *Open with…* for several files at once (README §3.11): one `ACTION_SEND_MULTIPLE` to the app the user picks. */
object OpenWith {
    /** What goes into the intent: the URIs in the order picked, and one type that covers all of them. */
    data class Send<U>(val uris: List<U>, val mime: String)

    /** [files] as (URI, MIME type), in the order the receiver should get them (Media Cutter lays them out so). */
    fun <U> send(files: List<Pair<U, String>>): Send<U> = Send(files.map { it.first }, sharedMime(files.map { it.second }))

    /** The most specific type covering all of [mimes]: the type itself when all share it, `video/*` for mixed videos, else `*/*`. */
    fun sharedMime(mimes: List<String>): String {
        val types = mimes.distinct()
        types.singleOrNull()?.let { return it }
        val family = types.map { it.substringBefore('/') }.distinct().singleOrNull()
        return if (family == null || family == "*") "*/*" else "$family/*"
    }

    /** The entries whose paths are in [selection], in the selection's order, not the listing's. */
    fun <T> inSelectionOrder(selection: Collection<String>, entries: List<T>, path: (T) -> String): List<T> {
        val byPath = entries.associateBy(path)
        return selection.mapNotNull { byPath[it] }
    }
}
