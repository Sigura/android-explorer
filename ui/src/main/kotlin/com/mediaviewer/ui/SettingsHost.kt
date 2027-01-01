package com.mediaviewer.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.settings.AppSettings
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.thumbs.ThumbnailSource
import kotlinx.coroutines.flow.StateFlow

enum class Overlay { SETTINGS, ERROR_LOG, PLAYER, SEARCH }

/** What the settings and error log screens use of the app; `AppViewModel` on Android. */
interface SettingsHost {
    val settings: StateFlow<AppSettings>
    val settingsStore: SettingsStorage
    val errors: ErrorReporter
    val thumbnails: ThumbnailSource<*, *>

    /** The home screen's sections this platform has, in their default order. */
    val homeSections: List<String>
    fun showOverlay(o: Overlay?)
    fun toggleFavourite(path: String)

    /** The SSH hosts of the home screen (Linux), for their colours in Settings; none elsewhere. */
    fun sshHostAliases(): List<String> = emptyList()

    /** The Docker hosts checked in this run (Linux), for the reasons in Settings; null elsewhere. */
    val dockerHosts: StateFlow<List<DockerHost>>? get() = null

    /** The AWS profiles and what their last check found (Linux), for the reasons in Settings; null elsewhere. */
    val awsAccounts: StateFlow<AwsAccounts>? get() = null

    /** Settings → AWS: Refresh. */
    fun refreshAws(force: Boolean) {}

    /** Settings → AWS: Sign in and Cancel on an SSO profile whose session expired. */
    fun signInAws(profile: String) {}

    fun cancelAwsSignIn(profile: String) {}
}

/** The editor's font for code: JetBrains Mono when `bundled`, else the system monospace. */
val LocalCodeFont = staticCompositionLocalOf<(bundled: Boolean) -> FontFamily> { error("no code font") }
