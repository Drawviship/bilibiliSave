package app.bilibilisave

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.bilibilisave.core.net.NetworkMonitor
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.ui.BiliSaveAppRoot
import app.bilibilisave.ui.motion.MotionProvider
import app.bilibilisave.ui.theme.BiliSaveTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Breaking a parked work request out of its backoff needs `force = true` (REPLACE), but
        // REPLACE also cancels a running worker. Doing it here — the one place we know a human
        // opened the app — avoids the case where WorkManager started this process to run the
        // worker and Application.onCreate replaced (and killed) that very work.
        ServiceLocator.ensureBackgroundFill()
        // The background player puts a media notification in the shade; Android 13+ only shows it
        // with this permission. Denying it does not stop playback — the notification is just
        // invisible — so this is a plain best-effort ask, not a gate.
        requestNotificationPermissionIfNeeded()
        setContent {
            // One motion policy for the whole tree: the in-app switch plus Android's animator
            // duration scale (accessibility "remove animations", developer options).
            val motionEnabled by ServiceLocator.settings.uiMotionFlow.collectAsState()
            MotionProvider(enabled = motionEnabled) {
                BiliSaveTheme {
                    BiliSaveAppRoot()
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onStart() {
        super.onStart()
        // A process that was in the background can miss connectivity callbacks entirely.
        NetworkMonitor.refresh(this)
        NetworkMonitor.startWatch()
    }

    override fun onStop() {
        NetworkMonitor.stopWatch()
        super.onStop()
    }

    private companion object {
        const val REQUEST_NOTIFICATIONS = 1001
    }
}
