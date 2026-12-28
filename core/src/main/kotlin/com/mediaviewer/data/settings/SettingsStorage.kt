package com.mediaviewer.data.settings

import com.mediaviewer.domain.FolderSort
import com.mediaviewer.domain.SearchPrefs
import kotlinx.coroutines.flow.StateFlow

/** The app's settings and what it remembers between runs; writes are asynchronous, the flows update at once. */
interface SettingsStorage {
    val settings: StateFlow<AppSettings>
    val recent: StateFlow<List<RecentFolder>>
    val session: SlideshowSession?

    /** The recent files folder open when the app stopped (todo §12): restored before *Recent*, which it never enters. */
    val lastRecentFolder: String?

    /** Sort chosen in a folder's top bar, by folder path (README §2, "Folder view"); oldest dropped first. */
    val folderSorts: StateFlow<Map<String, FolderSort>>

    /** Favourite files put in order by hand, by folder path; oldest dropped first. */
    val favouriteOrders: StateFlow<Map<String, List<String>>>

    /** Home screen sections put in order by hand (`favourites`, `storage`): their paths, first to last. */
    val homeOrders: StateFlow<Map<String, List<String>>>

    /** *Search files*: the last search, folders searched before and earlier searches. */
    val search: StateFlow<SearchPrefs>

    suspend fun load()
    fun update(transform: (AppSettings) -> AppSettings)
    fun updateRecent(transform: (List<RecentFolder>) -> List<RecentFolder>)

    /** Remembers [sort] for [path]; null goes back to the default order. */
    fun setFolderSort(path: String, sort: FolderSort?)
    fun setFavouriteOrder(path: String, order: List<String>?)
    fun setHomeOrder(section: String, order: List<String>)
    fun saveSearch(prefs: SearchPrefs)
    fun saveLastRecentFolder(path: String?)
    fun saveSession(s: SlideshowSession?)

    companion object {
        const val MAX_RECENT = 50
        const val MAX_RECENT_FILES = 2000
        /** The home panel's width; at most half the window, which only the screen knows. */
        const val HOME_PANEL_MIN_DP = 240
        const val HOME_PANEL_MAX_DP = 2000
        const val INFO_PANEL_MIN_DP = 240
    }
}
