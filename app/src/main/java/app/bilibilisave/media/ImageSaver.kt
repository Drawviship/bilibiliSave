package app.bilibilisave.media

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.bilibilisave.core.net.await
import app.bilibilisave.di.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Writes a comment picture into the system gallery (`Pictures/BiliSave`).
 *
 * Two code paths, because the storage rules changed in API 29:
 *
 *  - **29+** — [MediaStore] with `RELATIVE_PATH` + `IS_PENDING`. No permission at all, and the
 *    entry only becomes visible once the bytes are fully written, so the gallery never scans a
 *    half-written file.
 *  - **26–28** — the legacy public `Pictures` directory, which *does* need
 *    `WRITE_EXTERNAL_STORAGE` (requested by the caller). The file is announced with
 *    [MediaScannerConnection.scanFile]; without the scan it is on disk but invisible in the
 *    gallery app until the next full media scan.
 *
 * The image is fetched with the app's normal [okhttp3.OkHttpClient], not from Coil's cache: Coil
 * stores its own resized/transcoded copy, and re-downloading the original is what gives the user
 * the picture they actually asked to keep.
 */
object ImageSaver {

    /** Album shown under `Pictures/` and as the MediaStore bucket name. */
    const val ALBUM = "BiliSave"

    /**
     * Refuse absurd payloads. A comment picture is normally a few hundred KB; anything past this
     * is not something the user asked to save, and buffering it in memory just to write it out
     * would be the easiest way to OOM on a 200 MB "image".
     */
    private const val MAX_BYTES = 20L * 1024 * 1024

    sealed interface Outcome {
        data class Saved(val uri: Uri) : Outcome

        /** [reason] is user-facing text: offline, a rejected request, or a refused permission. */
        data class Failed(val reason: String) : Outcome
    }

    /** `WRITE_EXTERNAL_STORAGE` is only needed before Android 10. */
    fun needsLegacyPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun permission(): String = Manifest.permission.WRITE_EXTERNAL_STORAGE

    fun hasPermission(context: Context): Boolean =
        !needsLegacyPermission() ||
            ContextCompat.checkSelfPermission(
                context.applicationContext,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED

    /**
     * Downloads [url] and stores it in the gallery. Blocking (network + disk): call from IO.
     *
     * Every failure is reported as [Outcome.Failed] rather than thrown — saving a picture is a
     * side action, and an exception here must not take the viewer (or the player under it) down.
     */
    suspend fun save(context: Context, url: String): Outcome = withContext(Dispatchers.IO) {
        if (!hasPermission(context)) {
            return@withContext Outcome.Failed("没有存储权限，无法保存")
        }
        val bytes = try {
            download(url)
        } catch (error: IOException) {
            return@withContext Outcome.Failed(
                if (!ServiceLocator.isOnline()) {
                    "当前没有网络，图片没能下载"
                } else {
                    "图片下载失败，请稍后再试"
                },
            )
        }
        val mime = sniffMimeType(bytes)
        val fileName = "bili_${System.currentTimeMillis()}.${extensionFor(mime)}"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, bytes, fileName, mime)
        } else {
            saveToPublicPictures(context, bytes, fileName, mime)
        }
    }

    private suspend fun download(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        return ServiceLocator.httpClient.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw IOException("http ${response.code}")
            val declared = response.body.contentLength()
            if (declared > MAX_BYTES) throw IOException("image too large: $declared")
            val bytes = response.body.bytes()
            if (bytes.size > MAX_BYTES) throw IOException("image too large: ${bytes.size}")
            if (bytes.isEmpty()) throw IOException("empty image")
            bytes
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mime: String,
    ): Outcome {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/$ALBUM",
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
            ?: return Outcome.Failed("无法写入相册")
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
        }.getOrNull()
        if (written == null) {
            // Leave no pending (invisible but space-consuming) row behind.
            runCatching { resolver.delete(uri, null, null) }
            return Outcome.Failed("无法写入相册")
        }
        val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        // If the row cannot be published it never becomes visible in the gallery, so reporting a
        // success here would be a lie (and would leave an invisible file behind): drop the row.
        val published = runCatching { resolver.update(uri, publish, null, null) }.getOrNull()
        if (published == null || published <= 0) {
            runCatching { resolver.delete(uri, null, null) }
            return Outcome.Failed("无法写入相册")
        }
        return Outcome.Saved(uri)
    }

    @Suppress("DEPRECATION")
    private fun saveToPublicPictures(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mime: String,
    ): Outcome {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            ALBUM,
        )
        if (!dir.exists() && !dir.mkdirs()) return Outcome.Failed("无法创建相册目录")
        val file = File(dir, fileName)
        val written = runCatching { file.writeBytes(bytes) }
        if (written.isFailure) {
            runCatching { file.delete() }
            return Outcome.Failed("无法写入相册")
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
        return Outcome.Saved(Uri.fromFile(file))
    }

    /**
     * Content type from the magic bytes, not from the URL: Bilibili's `img_src` has no extension
     * and the CDN may answer with webp regardless of what it was called.
     */
    private fun sniffMimeType(bytes: ByteArray): String {
        fun at(index: Int): Int = if (index < bytes.size) bytes[index].toInt() and 0xFF else -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "image/jpeg"
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> "image/png"
            at(0) == 'G'.code && at(1) == 'I'.code && at(2) == 'F'.code -> "image/gif"
            at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code ->
                "image/webp"
            else -> "image/jpeg"
        }
    }

    private fun extensionFor(mime: String): String = when (mime) {
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> "jpg"
    }
}
