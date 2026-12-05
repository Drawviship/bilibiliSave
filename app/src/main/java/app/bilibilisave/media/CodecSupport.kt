package app.bilibilisave.media

import android.media.MediaCodecList
import android.util.Log

/**
 * What this device can actually decode.
 *
 * Bilibili answers `qn=127` + `fnval=4048` with *every* rendition the account is entitled to,
 * including 4K/8K HEVC, AV1 and Dolby Vision. Picking the tallest track blindly meant that a video
 * whose only high rendition is Dolby Vision or AV1 landed on a codec the phone has no decoder for:
 * `MediaCodec` initialisation failed, ExoPlayer went to `STATE_IDLE`, and the screen stayed black
 * while the error was swallowed. That is exactly the "some videos never load" symptom.
 *
 * The list is queried once per process from [MediaCodecList]; it is advisory but conservative in
 * the right direction (an unknown codec id is *not* rejected, so nothing that used to play stops
 * playing because of a parsing gap here).
 */
object CodecSupport {

    private const val TAG = "CodecSupport"

    /** DASH `codecid` values Bilibili actually uses. */
    const val CODEC_AVC = 7
    const val CODEC_HEVC = 12
    const val CODEC_AV1 = 13

    private val videoMimes: Set<String> by lazy { supportedMimes("video/") }
    private val audioMimes: Set<String> by lazy { supportedMimes("audio/") }

    private fun supportedMimes(prefix: String): Set<String> = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        list.codecInfos
            .filter { !it.isEncoder }
            .flatMap { it.supportedTypes.toList() }
            .filter { it.startsWith(prefix) }
            .toSet()
            .also { Log.i(TAG, "$prefix decoders=${it.sorted()}") }
    }.getOrElse {
        Log.w(TAG, "codec list unavailable, assuming everything supported", it)
        emptySet()
    }

    /**
     * True when the platform has a decoder for this DASH video codec.
     *
     * An empty mime set (the query failed) means "unknown" rather than "unsupported": refusing
     * every track would break playback entirely, which is far worse than the occasional decoder
     * error this is meant to prevent.
     */
    fun supportsVideoCodecId(codecid: Int): Boolean {
        if (videoMimes.isEmpty()) return true
        return when (codecid) {
            CODEC_AVC -> "video/avc" in videoMimes
            CODEC_HEVC -> "video/hevc" in videoMimes
            CODEC_AV1 -> "video/av01" in videoMimes
            // Unknown id: do not exclude it, it may be a codec name we simply do not map.
            else -> true
        }
    }

    /**
     * True when the audio track's codec is decodable.
     *
     * Same rule as video: only the Dolby/FLAC families are rejected, and only when the device
     * genuinely has no decoder for them. They are the ones phones routinely lack, and they are the
     * highest `id` in some responses, so the old "take the biggest id" rule selected them
     * preferentially.
     */
    fun supportsAudioCodecId(codecid: Int, codecs: String?): Boolean {
        if (audioMimes.isEmpty()) return true
        val name = codecs.orEmpty().lowercase()
        return when {
            name.startsWith("ec-3") || name.startsWith("ac-3") -> "audio/eac3" in audioMimes || "audio/ac3" in audioMimes
            name.startsWith("flac") -> "audio/flac" in audioMimes
            name.startsWith("mp4a") -> "audio/mp4a-latm" in audioMimes
            name.startsWith("opus") -> "audio/opus" in audioMimes
            codecid == 0 -> true
            else -> true
        }
    }

    /** Dolby Vision profiles need a licensed decoder; almost no phone has one for DASH streams. */
    fun isDolbyVision(codecs: String?): Boolean {
        val name = codecs.orEmpty().lowercase()
        return name.startsWith("dvhe") || name.startsWith("dvh1") ||
            name.startsWith("dav1") || name.startsWith("dva1")
    }
}
