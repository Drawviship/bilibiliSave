package app.bilibilisave

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.bilibilisave.core.net.NetworkMonitor
import app.bilibilisave.ui.BiliSaveAppRoot
import app.bilibilisave.ui.theme.BiliSaveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BiliSaveTheme {
                BiliSaveAppRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A process that was in the background can miss connectivity callbacks entirely; probe
        // once whenever the UI comes back.
        NetworkMonitor.refresh(this)
    }
}
