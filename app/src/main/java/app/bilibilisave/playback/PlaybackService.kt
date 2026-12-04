package app.bilibilisave.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.bilibilisave.MainActivity

/**
 * Hosts the media session for [PlaybackSession]'s player, which is what keeps playback running
 * when the app goes to the background and puts the media notification in the shade.
 *
 * The service does **not** own the player: the player screen creates it through [PlaybackSession],
 * so leaving the screen and coming back reuses the same decoder, and the notification's controls
 * act on exactly the stream the screen shows. The service only exists while playback does — it
 * starts when playback starts and stops itself as soon as the player goes idle.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    /**
     * Stops the service when the player is stopped (back button, notification's stop action).
     *
     * Without it the foreground service — and its notification — outlived the playback it
     * described and sat in the shade until the app was killed.
     */
    private val stopWhenIdle = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE) stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val exo = PlaybackSession.player(this)
        mediaSession = MediaSession.Builder(this, exo)
            .setSessionActivity(openAppIntent())
            .build()
        exo.addListener(stopWhenIdle)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away while paused should not leave a silent foreground service behind;
        // while playing, the media notification keeps it (and playback) alive.
        if (PlaybackSession.current()?.isPlaying != true) stopSelf()
    }

    override fun onDestroy() {
        PlaybackSession.current()?.removeListener(stopWhenIdle)
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        /**
         * Starts the service if it is not running.
         *
         * Plain `startService`, not `startForegroundService`: [MediaSessionService] promotes itself
         * to the foreground when playback begins, and a `startForegroundService` call that then
         * finds an idle player would trip the five-second foreground deadline.
         */
        fun start(context: Context) {
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, PlaybackService::class.java),
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, PlaybackService::class.java),
                )
            }
        }
    }
}
