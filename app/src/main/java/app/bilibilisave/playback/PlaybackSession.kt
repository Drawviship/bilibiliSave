package app.bilibilisave.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * The one ExoPlayer the whole app plays through.
 *
 * It lives outside the player screen (and outside [PlaybackService]) on purpose: the screen can
 * leave the composition — pushing an uploader space on top, or the app going to the background —
 * without tearing the decoder down. The service wraps this same instance in a `MediaSession` so the
 * notification controls and the on-screen controls drive one player instead of two.
 *
 * Never call `release()` on this player from a screen; [PlaybackService] owns the session and the
 * screen only stops playback when it is dismissed.
 */
@OptIn(UnstableApi::class)
object PlaybackSession {

    @Volatile
    private var player: ExoPlayer? = null

    /** Returns the process-wide player, creating it on first use. */
    fun player(context: Context): ExoPlayer {
        player?.let { return it }
        synchronized(this) {
            player?.let { return it }
            val created = ExoPlayer.Builder(context.applicationContext).build().apply {
                playWhenReady = true
                repeatMode = Player.REPEAT_MODE_OFF
                // Audio focus: a call or another app's playback pauses/resumes this one instead of
                // talking over it. `handleAudioFocus = true` is what ties the session to the
                // system's focus rules.
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
            }
            player = created
            return created
        }
    }

    /** Current instance, or null before the first screen asked for one. */
    fun current(): ExoPlayer? = player
}
