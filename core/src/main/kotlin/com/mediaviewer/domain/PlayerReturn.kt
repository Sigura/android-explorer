package com.mediaviewer.domain

/**
 * What an external video player reports when it returns (todo §3.6, §13.4). MX Player, asked with
 * `return_result`, sets `position` and `duration` (ms, `Int`) and `end_by` (`playback_completion`
 * or `user`); VLC sets `extra_position` and `extra_duration` (ms, `Long`); Just Player and
 * mpv-android follow MX Player's names (**verify**). The keys don't overlap, so one reader serves
 * them all, also when the system chooser picked the player. Pure Kotlin.
 */
object PlayerReturn {
    /** Keys of the result intent that hold milliseconds, as `Int` or `Long`. */
    val NUMBER_KEYS = listOf("extra_position", "extra_duration", "position", "duration")
    val TEXT_KEYS = listOf("end_by")

    class Report(val positionMs: Long?, val durationMs: Long?, val completed: Boolean)

    /** The player's report from its result extras; null when it says nothing, so the old position stays. */
    fun read(extras: Map<String, Any?>): Report? {
        fun ms(key: String) = (extras[key] as? Number)?.toLong()?.takeIf { it >= 0 }
        val completed = extras["end_by"] == "playback_completion"
        val position = ms("extra_position") ?: ms("position")
        val duration = (ms("extra_duration") ?: ms("duration"))?.takeIf { it > 0 }
        if (position == null && !completed) return null
        return Report(position, duration, completed)
    }

    /**
     * The position to save for a video and whether it is finished (the book rule,
     * [Book.isFinished]); null to save nothing. Like the slideshow, only a video that has a
     * listening position ([listened]) or is longer than [longMs] is remembered. [knownDurationMs]
     * (from `meta.db`) stands in when the player doesn't say.
     */
    fun toSave(r: Report, knownDurationMs: Long?, listened: Boolean, longMs: Long): Pair<Long, Boolean>? {
        val duration = r.durationMs ?: knownDurationMs?.takeIf { it > 0 }
        if (!listened && (longMs <= 0 || (duration ?: 0) <= longMs)) return null
        val position = r.positionMs ?: 0L
        val finished = r.completed || (duration != null && Book.isFinished(position, duration))
        return position to finished
    }
}
