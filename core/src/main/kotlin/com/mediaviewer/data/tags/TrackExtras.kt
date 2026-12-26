package com.mediaviewer.data.tags

import com.mediaviewer.domain.Chapter
import com.mediaviewer.domain.Lyrics

/** What the player screen shows beside the controls for one file (todo §4.1, §4.4, §4.5). */
data class TrackExtras<out C>(
    val path: String,
    val chapters: List<Chapter> = emptyList(),
    val lyrics: Lyrics? = null,
    /** Title tag, when there is one and it differs from the file name. */
    val tagTitle: String? = null,
    /** The picture the player shows: an embedded one, the folder's, or a video frame. */
    val cover: C? = null,
)
