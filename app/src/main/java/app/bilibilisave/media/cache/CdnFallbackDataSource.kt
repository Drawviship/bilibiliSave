package app.bilibilisave.media.cache

import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Tries a track's CDN candidates in order until one delivers its bytes.
 *
 * Bilibili hands out several equivalent URLs for the same track (`backupUrl`). Without this, a
 * single unreachable host fails the whole video: the player waits out the connect timeout and
 * reports an error even though a sibling URL would have played immediately.
 *
 * ## Failover on read, not only on open
 *
 * Retrying only inside [open] covered "the host refuses the connection" but not the much more
 * common failure on a mobile network: the connection is established, the first megabytes arrive,
 * and then the stream stalls or the peer closes it. ExoPlayer saw a plain `IOException` and
 * aborted playback, while every sibling URL was fine. [read] therefore also fails over: once the
 * current candidate errors mid-stream, the next one is opened at the *current* byte offset, so
 * the caller sees one continuous, gapless stream.
 *
 * Each candidate is tried at most once per position, which keeps an "everything is broken" case
 * from turning into a retry storm: after the list is exhausted the last error is thrown to
 * media3, whose own load-error policy takes over.
 */
class CdnFallbackDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val candidates: List<String>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CdnFallbackDataSource(upstream, candidates)
}

private class CdnFallbackDataSource(
    private val factory: DataSource.Factory,
    private val candidates: List<String>,
) : DataSource {

    private val listeners = ArrayList<TransferListener>(1)
    private var delegate: DataSource? = null
    private var openedUri: Uri? = null

    /** Absolute position the delegate was opened at. */
    private var openedPosition = 0L

    /** Bytes handed to the reader since that open; [position] is the sum of the two. */
    private var bytesRead = 0L

    /** Candidate URIs already tried for the current read position, so none is retried. */
    private val exhausted = HashSet<String>()

    /** Total length of the track as answered by the CDN, or -1 when it was not disclosed. */
    private var totalLength = -1L

    private val position: Long get() = openedPosition + bytesRead

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        exhausted.clear()
        val requested = dataSpec.uri.toString()
        // The first candidate is the URI the media source was built with; the rest are fallbacks.
        val ordered = (listOf(requested) + candidates).filter { it.isNotBlank() }.distinct()
        var failure: IOException? = null
        for (uri in ordered) {
            try {
                val spec = if (uri == requested) dataSpec else dataSpec.withUri(Uri.parse(uri))
                val length = openCandidate(spec, uri)
                return length
            } catch (e: IOException) {
                failure = e
                exhausted += uri
            }
        }
        throw failure ?: IOException("no CDN candidate worked for $requested")
    }

    /** Opens one candidate and records its accounting; throws on failure. */
    private fun openCandidate(spec: DataSpec, uri: String): Long {
        val source = factory.createDataSource()
        listeners.forEach(source::addTransferListener)
        try {
            val length = source.open(spec)
            delegate = source
            openedUri = Uri.parse(uri)
            openedPosition = spec.position
            bytesRead = 0L
            if (length > 0) totalLength = openedPosition + length
            return length
        } catch (e: IOException) {
            runCatching { source.close() }
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val current = checkNotNull(delegate) { "open() must be called before read()" }
        try {
            val read = current.read(buffer, offset, length)
            if (read > 0) bytesRead += read
            return read
        } catch (e: IOException) {
            // Mid-stream failure: hand the same range to the next candidate instead of failing the
            // whole playback. `length` is what the caller asked for right now, so the failover is
            // byte-exact and the reader never notices the switch.
            Log.w(TAG, "stream failed at ${position}, failing over: ${e.message}")
            return try {
                failover(buffer, offset, length, e)
            } catch (fatal: IOException) {
                // Nothing left to try: drop the dead delegate so media3's own retry starts from a
                // clean data source instead of reading from a socket that is already closed.
                delegate?.let { runCatching { it.close() } }
                delegate = null
                throw fatal
            }
        }
    }

    /**
     * Re-opens the next untried candidate at the current position.
     *
     * @return the number of bytes read from the new candidate.
     */
    private fun failover(
        buffer: ByteArray,
        offset: Int,
        length: Int,
        cause: IOException,
    ): Int {
        val requested = openedUri ?: throw cause
        val start = position
        var failure: IOException = cause
        for (uri in candidates) {
            if (uri in exhausted || uri == requested.toString()) continue
            val remaining = if (totalLength > 0) (totalLength - start).coerceAtLeast(0L) else -1L
            // -1 means "read to the end of the resource", which is the only safe length when the
            // CDN never disclosed its size.
            val spec = DataSpec.Builder()
                .setUri(Uri.parse(uri))
                .setPosition(start)
                .apply { if (remaining > 0) setLength(remaining) }
                .build()
            try {
                openCandidate(spec, uri)
                val read = delegate!!.read(buffer, offset, length)
                // Count what the new candidate delivered: `bytesRead` drives the position the
                // *next* failover resumes at, so leaving it at zero would replay this byte range.
                if (read > 0) bytesRead += read
                return read
            } catch (e: IOException) {
                // Close the failed candidate before trying the next one: the delegate still points
                // at it, and the next `openCandidate` would overwrite that reference — leaking the
                // connection until the whole stream was closed.
                delegate?.let { runCatching { it.close() } }
                delegate = null
                failure = e
                exhausted += uri
            }
        }
        exhausted.clear()
        throw failure
    }

    override fun close() {
        delegate?.let { runCatching { it.close() } }
        delegate = null
        openedUri = null
        openedPosition = 0L
        bytesRead = 0L
        totalLength = -1L
        exhausted.clear()
    }

    override fun getUri(): Uri? = openedUri

    private companion object {
        const val TAG = "CdnFallback"
    }
}
