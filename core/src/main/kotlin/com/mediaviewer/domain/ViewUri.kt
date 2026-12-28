package com.mediaviewer.domain

/**
 * Android's VIEW intents: the file path a `file:` or `content:` URI stands for, so the file opens in
 * its folder like any other. MediaStore's `_data` column is asked first (on the device); these are the
 * guesses after it, each to be checked for a readable file.
 */
object ViewUri {
    const val EXTERNAL_STORAGE_DOCS = "com.android.externalstorage.documents"
    private const val PRIMARY = "/storage/emulated/0"

    /**
     * [path] is the URI's decoded path, [documentId] its document id when it is a document URI.
     * Returns the paths to try, most likely first.
     */
    fun candidates(scheme: String?, authority: String?, path: String?, documentId: String?): List<String> {
        if (scheme == "file") return listOfNotNull(path?.takeIf { it.startsWith("/") })
        if (scheme != "content") return emptyList()
        val out = ArrayList<String>()
        documentId?.let { id ->
            // Downloads: `raw:/storage/emulated/0/Download/a.pdf`.
            if (id.startsWith("raw:")) out += id.removePrefix("raw:")
            if (authority == EXTERNAL_STORAGE_DOCS) {
                val volume = id.substringBefore(':')
                val rest = id.substringAfter(':', "")
                val root = when (volume) {
                    "primary" -> PRIMARY
                    "home" -> "$PRIMARY/Documents"
                    else -> "/storage/$volume"
                }
                out += if (rest.isEmpty()) root else "$root/$rest"
            }
        }
        // FileProviders that serve a whole volume put the absolute path in the URI
        // (`/root/storage/emulated/0/DCIM/a.jpg`), or the part under the shared storage (`/external_files/DCIM/a.jpg`).
        if (path != null) {
            for (mark in listOf("/storage/", "/sdcard/", "/mnt/")) {
                val i = path.indexOf(mark)
                if (i >= 0) out += path.substring(i)
            }
            val segs = path.trim('/').split('/')
            if (segs.size > 1 && segs[0] in SHARED_ROOT_NAMES) out += PRIMARY + "/" + segs.drop(1).joinToString("/")
        }
        return out.distinct()
    }

    /** Names FileProviders commonly give the shared storage root (`<external-path name=… path="."/>`); not `external`, MediaStore's volume. */
    private val SHARED_ROOT_NAMES = setOf("external_files", "external_storage", "external_path")
}
