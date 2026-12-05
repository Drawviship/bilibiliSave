package app.bilibilisave.media.cache

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Tries a track's CDN candidates in order until one connects.
 *
 * Bilibili hands out several equivalent URLs for the same track (`backupUrl`). Without this, a
 * single unreachable host fails the whole video: the player waits out the connect timeout and
 * reports an error even though a sibling URL would have played immediately. That is exactly what
 * made "some videos load forever" — the first URL was a P2P node or an edge host the carrier
 * refuses, while the backups were fine.
 *
 * Only the transport is retried, not the media: each candidate gets a fresh data source, and the
 * [DataSpec] (position/length, i.e. the byte range already being read) is carried over unchanged.
 * Cache keys live on the `MediaItem`, so switching hosts never changes which bytes are cached.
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

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        val requested = dataSpec.uri.toString()
        // The first candidate is the URI the media source was built with; the rest are fallbacks.
        val ordered = (listOf(requested) + candidates)
            .filter { it.isNotBlank() }
            .distinct()
        var failure: IOException? = null
        for (uri in ordered) {
            val source = factory.createDataSource()
            listeners.forEach(source::addTransferListener)
            try {
                val spec = if (uri == requested) dataSpec else dataSpec.withUri(Uri.parse(uri))
                val length = source.open(spec)
                delegate = source
                openedUri = Uri.parse(uri)
                return length
            } catch (e: IOException) {
                failure = e
                runCatching { source.close() }
            }
        }
        throw failure ?: IOException("no CDN candidate worked for $requested")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(delegate) { "open() must be called before read()" }.read(buffer, offset, length)

    override fun close() {
        delegate?.let { runCatching { it.close() } }
        delegate = null
        openedUri = null
    }

    override fun getUri(): Uri? = openedUri
}
