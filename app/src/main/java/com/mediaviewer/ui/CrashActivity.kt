package com.mediaviewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import com.mediaviewer.MainActivity
import com.mediaviewer.data.CrashHandler
import kotlin.system.exitProcess

/**
 * Crash screen (README §3.5): runs in its own `:crash` process, so it works even when the app
 * itself can't start. Shows the report and offers to reset settings and clear caches.
 */
class CrashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val report = CrashHandler.takeReport(this) ?: "No crash details were saved."
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    CrashScreen(
                        report,
                        CrashActions(
                            reset = { CrashHandler.resetSettings(this) },
                            clearCache = { CrashHandler.clearCache(this) },
                            restart = ::restart,
                            copy = { copy(report) },
                            close = ::quit,
                        ),
                    )
                }
            }
        }
    }

    private fun copy(report: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Media Viewer crash", report))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun restart() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        quit()
    }

    private fun quit() {
        finishAndRemoveTask()
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }
}
