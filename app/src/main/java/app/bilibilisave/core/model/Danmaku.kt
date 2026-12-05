package app.bilibilisave.core.model

/**
 * Danmaku (bullet comment) model plus a hand-rolled protobuf decoder.
 *
 * `/x/v2/dm/wbi/web/seg.so` returns a binary `DmSegMobileReply`. Pulling in `protobuf-javalite`
 * for two message types would add a code generator to the build, so the wire format is decoded
 * directly here — it is ~80 lines and completely stable.
 *
 * Wire format reference: field tag = `(fieldNumber shl 3) or wireType`; wireType 0 = varint,
 * 2 = length-delimited, 5 = fixed32, 1 = fixed64.
 */
data class DanmakuElem(
    val id: Long = 0,
    /** Playback offset in milliseconds. */
    val progressMs: Long = 0,
    /** 1-3 = scrolling, 4 = bottom, 5 = top, 6 = reverse, 7+ = advanced/scripted. */
    val mode: Int = 1,
    val fontSize: Int = 25,
    val color: Int = 0xFFFFFF,
    val content: String = "",
    val weight: Int = 0,
    val pool: Int = 0,
) {
    val isScrolling: Boolean get() = mode in 1..3 || mode == 6
    val isTop: Boolean get() = mode == 5
    val isBottom: Boolean get() = mode == 4

    /** Advanced (positioned/animated), code and BAS danmaku are not rendered. */
    val isRenderable: Boolean
        get() = content.isNotBlank() && (isScrolling || isTop || isBottom) && pool == 0
}

/**
 * Local danmaku shielding rules, the same knobs the official player's 弹幕设置 exposes.
 *
 * [minWeight] is the "弹幕等级" filter: Bilibili scores every danmaku 0-10 on the server (content
 * quality / length, used by its own 智能云屏蔽) and ships that score as `weight`. It is NOT the
 * sender's account level — the danmaku API never sends one — so the filter is expressed against
 * the score, not against "Lv6 users".
 *
 * The other three rules are structural: hide a whole layout type, or drop comments containing a
 * word. All of them are cheap enough to apply once when the list changes rather than per frame.
 */
data class DanmakuFilter(
    /** Hide danmaku whose server-side quality weight is below this. `0` disables the filter. */
    val minWeight: Int = 0,
    val hideScroll: Boolean = false,
    val hideTop: Boolean = false,
    val hideBottom: Boolean = false,
    val keywords: List<String> = emptyList(),
) {
    val isNoop: Boolean
        get() = minWeight <= 0 && !hideScroll && !hideTop && !hideBottom && keywords.isEmpty()

    fun accepts(elem: DanmakuElem): Boolean {
        if (minWeight > 0 && elem.weight < minWeight) return false
        if (hideScroll && elem.isScrolling) return false
        if (hideTop && elem.isTop) return false
        if (hideBottom && elem.isBottom) return false
        if (keywords.isNotEmpty()) {
            val text = elem.content
            if (keywords.any { text.contains(it, ignoreCase = true) }) return false
        }
        return true
    }

    /** Applies this filter, returning the original list untouched when nothing is filtered. */
    fun apply(items: List<DanmakuElem>): List<DanmakuElem> =
        if (isNoop) items else items.filter(::accepts)

    companion object {
        /** Highest weight seen in practice (the docs say 0-10; some segments carry 11). */
        const val MAX_WEIGHT = 10
    }
}

object DanmakuParser {

    /** Decodes a `DmSegMobileReply`. Returns an empty list for malformed input. */
    fun parse(bytes: ByteArray): List<DanmakuElem> {
        if (bytes.isEmpty()) return emptyList()
        return runCatching { doParse(bytes) }.getOrDefault(emptyList())
    }

    private fun doParse(bytes: ByteArray): List<DanmakuElem> {
        val reader = ProtoReader(bytes)
        val result = ArrayList<DanmakuElem>()
        while (reader.hasMore()) {
            val tag = reader.readTag()
            if (tag == 0) break
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == FIELD_ELEMS && wire == WIRE_LENGTH_DELIMITED) {
                // The length is untrusted: a half-written file, a truncated response or an HTML
                // error page served by a CDN all produce garbage here. `toInt()` on a huge varint
                // wraps negative, and `position + length` then walks backwards — the rest of the
                // segment threw AIOOBE, which `parse()` swallowed, so an entire 6-minute segment
                // silently disappeared with nothing in the log. Validate before using it.
                val length = reader.readVarint()
                if (length <= 0 || length > bytes.size - reader.position) break
                val end = reader.position + length.toInt()
                readElem(reader, end)?.let(result::add)
                // Always advance past the element we just read, even if `readElem` gave up early.
                reader.position = end
            } else {
                reader.skip(wire)
            }
        }
        return result
    }

    /** Reads one `DanmakuElem`; returns null when it carries no usable content. */
    private fun readElem(reader: ProtoReader, end: Int): DanmakuElem? {
        var id = 0L
        var progress = 0L
        var mode = 1
        var fontSize = 25
        var color = 0xFFFFFF
        var content = ""
        var weight = 0
        var pool = 0

        while (reader.position < end && reader.hasMore()) {
            val tag = reader.readTag()
            if (tag == 0) break
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == WIRE_VARINT -> id = reader.readVarint()
                field == 2 && wire == WIRE_VARINT -> progress = reader.readVarint()
                field == 3 && wire == WIRE_VARINT -> mode = reader.readVarint().toInt()
                field == 4 && wire == WIRE_VARINT -> fontSize = reader.readVarint().toInt()
                field == 5 && wire == WIRE_VARINT -> color = reader.readVarint().toInt() and 0xFFFFFF
                field == 7 && wire == WIRE_LENGTH_DELIMITED -> content = reader.readString()
                field == 9 && wire == WIRE_VARINT -> weight = reader.readVarint().toInt()
                field == 11 && wire == WIRE_VARINT -> pool = reader.readVarint().toInt()
                else -> reader.skip(wire)
            }
        }
        if (content.isBlank()) return null
        return DanmakuElem(
            id = id,
            progressMs = progress,
            mode = mode,
            fontSize = fontSize,
            color = color,
            content = content,
            weight = weight,
            pool = pool,
        )
    }

    private const val FIELD_ELEMS = 1
    private const val WIRE_VARINT = 0
    private const val WIRE_LENGTH_DELIMITED = 2
}

/** Minimal protobuf wire-format reader. Not thread-safe; one instance per message. */
private class ProtoReader(private val buf: ByteArray) {

    var position = 0

    fun hasMore(): Boolean = position < buf.size

    fun readTag(): Int = readVarint().toInt()

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (position < buf.size) {
            val b = buf[position++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) return result
        }
        return result
    }

    fun readString(): String {
        val length = readVarint()
        // Same untrusted-length problem as the element loop: a negative or oversized value must
        // not be turned into a substring range. Clamp to what is actually left in the buffer.
        if (length <= 0) return ""
        val remaining = buf.size - position
        if (remaining <= 0) return ""
        val take = if (length > remaining) remaining else length.toInt()
        val text = String(buf, position, take, Charsets.UTF_8)
        position += take
        return text
    }

    fun skip(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> position = (position + 8).coerceAtMost(buf.size)
            2 -> {
                val length = readVarint()
                if (length <= 0) return
                val remaining = buf.size - position
                position = if (length > remaining) buf.size else position + length.toInt()
            }
            5 -> position = (position + 4).coerceAtMost(buf.size)
            else -> position = buf.size
        }
    }
}
