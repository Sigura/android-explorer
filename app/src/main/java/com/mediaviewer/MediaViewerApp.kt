package com.mediaviewer

import com.mediaviewer.data.pdf.PdfFile
import com.mediaviewer.data.pdf.PdfGuard
import com.mediaviewer.data.pdf.PdfRendering
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import androidx.core.content.ContextCompat
import com.mediaviewer.data.fs.AndroidDroppedFiles
import com.mediaviewer.ui.AppServices
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.DroppedFiles
import java.io.File
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import android.graphics.Bitmap
import android.graphics.Typeface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.os.Build
import android.os.StrictMode
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import com.mediaviewer.data.CrashHandler
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.fs.AndroidFolderWatcher
import com.mediaviewer.data.fs.AndroidThermal
import com.mediaviewer.data.fs.AndroidReaders
import com.mediaviewer.data.fs.DriveReaders
import com.mediaviewer.data.fs.ThermalSource
import com.mediaviewer.data.fs.AndroidVolumes
import com.mediaviewer.data.fs.FolderWatcher
import com.mediaviewer.data.fs.MediaScan
import com.mediaviewer.data.fs.RecentFiles
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.VolumeSource
import com.mediaviewer.data.history.BookFolder
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.history.HistoryStore
import com.mediaviewer.data.meta.MetaStorage
import com.mediaviewer.data.meta.MetaStore
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.mtp.MtpDevices
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.settings.SettingsStore
import com.mediaviewer.data.settings.AppSettings
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.data.thumbs.Thumbnails
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.platform.AndroidClock
import com.mediaviewer.platform.AndroidLog
import com.mediaviewer.platform.Log
import com.mediaviewer.platform.SystemClock
import com.mediaviewer.playback.BookPlayback
import com.mediaviewer.playback.BookPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import com.mediaviewer.data.fs.Archives

/** Makers whose battery savers are known to stop background playback (dontkillmyapp.com). */
private val AGGRESSIVE_BATTERY_SAVERS = setOf("samsung", "xiaomi", "huawei", "honor", "oppo", "vivo", "oneplus", "realme", "meizu", "asus")

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Manual dependency container; the app is small enough not to need Hilt. */
class MediaViewerApp : Application(), SingletonImageLoader.Factory, AppServices {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val errors by lazy { ErrorReporter(filesDir, appScope) }
    override val settings: SettingsStorage by lazy { SettingsStore(dataStore, appScope, AppSettings(slideshowStartPaused = true)) }
    val meta: MetaStorage by lazy { MetaStore(this) }
    private val thumbnailsLazy = lazy<ThumbnailSource<ImageBitmap, Typeface>> {
        Thumbnails(meta, errors).also {
            it.remote = { entry -> mtp.thumbnail(entry) }
            it.remoteFolder = { path -> mtp.folderPreview(path) }
            it.recentFolder = { path -> recentFiles.preview(path) }
            it.packageManager = packageManager
            it.contentResolver = contentResolver
        }
    }
    override val thumbnails: ThumbnailSource<ImageBitmap, Typeface> by thumbnailsLazy

    /** Cameras and phones over USB (todo §9). */
    override val mtp: MtpDeviceAccess by lazy { MtpDevices(this, appScope, settings) }

    /** Recent files on the home screen (todo §12). */
    override val recentFiles: RecentFilesSource by lazy { RecentFiles(this) { settings.settings.value } }
    override val hasRecentFiles = true

    /** Listening history (todo §3.4): user data, unlike [meta]. */
    override val history: HistoryStorage by lazy { HistoryStore(this) }
    override val bookPlayer: BookPlayback<ImageBitmap> by lazy { BookPlayer(this) }

    /** Charset for playlists and text without a declared encoding (setting, else by device language). */
    fun legacyCharset(): java.nio.charset.Charset = try {
        java.nio.charset.Charset.forName(settings.settings.value.textCharset.ifEmpty { TextDecode.defaultLegacyCharset() })
    } catch (e: Exception) {
        Charsets.ISO_8859_1
    }

    /** Purges leftovers from disk on creation: first touch it off the main thread. */
    override val trash by lazy { Trash(filesDir) }

    override val volumes: VolumeSource by lazy { AndroidVolumes(this) }
    override val folderWatcher: FolderWatcher = AndroidFolderWatcher
    override val thermal: ThermalSource by lazy { AndroidThermal(this) }
    override val driveReaders: DriveReaders get() = AndroidReaders
    val pdfRendering: PdfRendering<Bitmap> = PdfFile

    override val appFilesDir: File get() = filesDir

    override fun hasStoragePermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    override fun watchMounts(onChange: () -> Unit): AutoCloseable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onChange()
        }
        ContextCompat.registerReceiver(
            this, receiver,
            IntentFilter().apply {
                listOf(Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_EJECT)
                    .forEach(::addAction)
                addDataScheme("file")
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return AutoCloseable { unregisterReceiver(receiver) }
    }

    override fun backgroundPlaybackSettings(): (() -> Unit)? {
        if (Build.MANUFACTURER.lowercase() !in AGGRESSIVE_BATTERY_SAVERS) return null
        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return null
        if (pm.isIgnoringBatteryOptimizations(packageName)) return null
        return {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                errors.notify("No battery settings found on this device", log = false)
            }
        }
    }

    /** `content://` and `file://` URIs on the clipboard, our own `Ctrl` + C included. */
    override suspend fun trackCover(path: String, px: Int): ImageBitmap? =
        com.mediaviewer.data.tags.TrackExtrasLoader.cover(path, px)?.asImageBitmap()

    override fun clipboardFiles(): DroppedFiles? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return null
        val clip = cm.primaryClip
        val uris = clip?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
            .filter { it.scheme == "content" || it.scheme == "file" }
        return if (uris.isEmpty()) null else AndroidDroppedFiles(this, uris)
    }

    /** Whether this app's main process last ended in a native crash; null below Android 11, which can't say. */
    private fun lastExitNativeCrash(): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return null
        val last = am.getHistoricalProcessExitReasons(packageName, 0, 5).firstOrNull { it.processName == packageName } ?: return null
        return last.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
    }

    override fun onCreate() {
        super.onCreate()
        Log.sink = AndroidLog
        SystemClock.clock = AndroidClock
        // The crash screen's own process needs nothing else (README §3.5).
        if (CrashHandler.isCrashProcess(this)) return
        CrashHandler.install(this)
        Archives.cacheDir = cacheDir
        PdfGuard.init(filesDir, lastExitNativeCrash(), android.os.Process.myPid())
        MediaScan.install(this)
        // Books on a camera or phone over USB (todo §11.4): their folders come from the device.
        BookFolder.device = object : BookFolder.Device {
            override fun list(folder: String): List<FileEntry>? = try {
                runBlocking { mtp.connection(folder)?.list(folder, showHidden = false) }
            } catch (e: java.io.IOException) {
                null
            }

            override fun copyOf(entry: FileEntry): java.io.File? = try {
                runBlocking { mtp.mirror.fetch(entry) }
            } catch (e: java.io.IOException) {
                null
            }

            override fun source(path: String): com.mediaviewer.data.tags.ByteSource? = try {
                runBlocking { mtp.connection(path)?.source(path) }
            } catch (e: java.io.IOException) {
                null
            }
        }
        if (BuildConfig.DEBUG) {
            // README §8: no main-thread disk I/O.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyLog().build(),
            )
        }
    }

    /** In the background with memory short, the system would kill the app next: thumbnails are cheap to make again. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND && thumbnailsLazy.isInitialized()) thumbnails.clearMemory()
    }

    /** Coil is used by the slideshow for full-screen images and animated GIF/WebP playback. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
            .diskCache(null)
            .build()
}

/** The Android services behind [AppViewModel], with their platform types (bitmaps, typefaces). */
val AppViewModel.app: MediaViewerApp get() = services as MediaViewerApp
