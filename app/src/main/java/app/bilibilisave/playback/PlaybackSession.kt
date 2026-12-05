package app.bilibilisave.playback

import android.content.Context
import android.util.Log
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
 *
 * ## Ownership
 *
 * Because there is exactly one player, "stop it when I leave" is only correct for the screen that
 * actually owns the current playback. A navigation push composes the *new* screen before the old
 * one is disposed ([androidx.compose.animation.AnimatedContent] runs both during the transition),
 * and the new screen prepares its source immediately. Without ownership, the outgoing screen's
 * `onDispose` then stopped the video the incoming screen had just started — a black picture with no
 * error and no retry, only occasionally because the window between "new screen prepared" and "old
 * screen disposed" is a few frames wide.
 *
 * Every player screen therefore identifies itself with a token: [claim] at prepare time, and
 * [releaseOwnership] from `onDispose`. Releasing a token that is no longer the current owner is a
 * no-op, so a stale screen can never stop the playback of the screen that replaced it.
 */
@OptIn(UnstableApi::class)
object PlaybackSession {

    private const val TAG = "PlaybackSession"

    @Volatile
    private var player: ExoPlayer? = null

    /** Token of the screen that currently drives [player], or null when nobody does. */
    @Volatile
    private var ownerToken: String? = null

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

    /**
     * Takes ownership of the player for [token].
     *
     * Called right before a screen installs its `MediaSource`. Taking over from another screen is
     * expected (that is what a navigation push does) and deliberately silent: the losing screen
     * will simply find out in [releaseOwnership] that it must not stop anything.
     */
    fun claim(token: String) {
        ownerToken = token
    }

    /** True when [token] is still the screen that drives the player. */
    fun isOwner(token: String): Boolean = ownerToken == token

    /**
     * Gives up the player if [token] still owns it; does nothing otherwise.
     *
     * @return true when the caller owned playback and it was stopped (so the caller may also tear
     *   down the media session and the foreground guard).
     */
    fun releaseOwnership(token: String): Boolean {
        synchronized(this) {
            if (ownerToken != token) {
                Log.i(TAG, "release ignored: playback was taken over by another screen")
                return false
            }
            ownerToken = null
        }
        player?.let { exo ->
            runCatching {
                exo.stop()
                exo.clearMediaItems()
                exo.playWhenReady = false
            }.onFailure { Log.w(TAG, "stop failed", it) }
        }
        return true
    }
}
