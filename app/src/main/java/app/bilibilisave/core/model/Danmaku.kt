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
                val length = reader.readVarint().toInt()
                val end = reader.position + length
                readElem(reader, end)?.let(result::add)
                reader.position = end.coerceAtMost(bytes.size)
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
        val length = readVarint().toInt()
        if (length <= 0) return ""
        val end = (position + length).coerceAtMost(buf.size)
        val text = String(buf, position, end - position, Charsets.UTF_8)
        position = end
        return text
    }

    fun skip(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> position = (position + 8).coerceAtMost(buf.size)
            2 -> {
                val length = readVarint().toInt()
                position = (position + length).coerceAtMost(buf.size)
            }
            5 -> position = (position + 4).coerceAtMost(buf.size)
            else -> position = buf.size
        }
    }
}
