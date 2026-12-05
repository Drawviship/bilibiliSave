package app.bilibilisave.media

import app.bilibilisave.core.model.PlayInfo

/**
 * The subset of a manifest's quality menu this device can actually decode.
 *
 * The menu is built from two parallel lists (`acceptQuality` / `acceptDescription`) and the player
 * addresses them by index, so they must always be filtered *together*. Offering a rendition the
 * device has no decoder for was a dead end: selecting it re-resolved the manifest at that `qn`, the
 * decoder failed at init, and the screen went black with nothing to click.
 */
object DecodableQualities {

    data class Menu(val ids: List<Int>, val labels: List<String>)

    /**
     * Filters the quality menu down to decodable renditions.
     *
     * A quality id with no matching entry in `dash.video` is kept: the manifest sometimes lists a
     * quality whose stream was not included, and hiding it would be guessing. Only ids for which a
     * rendition *is* present and known-undecodable are dropped, so the filter can only ever remove
     * an option that would certainly have failed.
     */
    fun of(info: PlayInfo): Menu {
        val ids = info.acceptQuality
        val labels = info.acceptDescription
        if (ids.isEmpty()) return Menu(emptyList(), emptyList())
        val videos = info.dash?.video.orEmpty().filter { it.url.isNotBlank() }
        if (videos.isEmpty()) return Menu(ids, labels)

        val keptIds = ArrayList<Int>(ids.size)
        val keptLabels = ArrayList<String>(ids.size)
        ids.forEachIndexed { index, qn ->
            val rendition = videos.firstOrNull { it.id == qn }
            val decodable = rendition == null || (
                CodecSupport.supportsVideoCodecId(rendition.codecid) &&
                    !CodecSupport.isDolbyVision(rendition.codecs)
                )
            if (decodable) {
                keptIds += qn
                keptLabels += labels.getOrNull(index) ?: "$qn"
            }
        }
        // Never hand back an empty menu: if every rendition looked undecodable the classification
        // is more suspect than the device, and an empty menu is a worse failure than a bad pick.
        return if (keptIds.isEmpty()) Menu(ids, labels) else Menu(keptIds, keptLabels)
    }
}
