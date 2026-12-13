package com.example.faceanonymizer

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Výstupní soubor ve veřejné složce Movies/FaceAnonymizer (MediaStore na Androidu 10+,
 * přímý soubor na starších). Totéž umí VideoRecorder; zde samostatně pro offline zpracování.
 */
class OutputStore(private val context: Context) {
    /** Druh výstupu: video do Movies, fotka do Pictures. */
    enum class Kind(val mime: String, val relativeDir: String) {
        VIDEO(MIME_MP4, "Movies"),
        IMAGE(MIME_JPEG, "Pictures"),
    }

    class Target(
        val uri: Uri?,
        val file: File?,
        val pfd: ParcelFileDescriptor?,
        /** Čitelné umístění pro uživatele. */
        val label: String,
        val kind: Kind = Kind.VIDEO,
    )

    fun create(displayName: String, kind: Kind = Kind.VIDEO): Target {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, kind.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${kind.relativeDir}/$SUBDIR")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = if (kind == Kind.VIDEO) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val uri = resolver.insert(collection, values)
                ?: throw IOException("MediaStore returned no URI for the new file.")
            val pfd = resolver.openFileDescriptor(uri, "rw")
            if (pfd == null) {
                resolver.delete(uri, null, null)
                throw IOException("Cannot open the MediaStore file.")
            }
            return Target(uri, null, pfd, "${kind.relativeDir}/$SUBDIR/$displayName", kind)
        }
        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(
            if (kind == Kind.VIDEO) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES,
        )
        val dir = File(base, SUBDIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create directory ${dir.path}")
        val file = uniqueFile(dir, displayName)
        return Target(null, file, null, file.absolutePath, kind)
    }

    /** Označí soubor jako hotový (viditelný v galerii). Vrací URI pro sdílení/otevření, pokud existuje. */
    fun publish(target: Target): Uri? {
        runQuietly { target.pfd?.close() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            target.uri?.let { uri ->
                val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, values, null, null)
                return uri
            }
        } else {
            target.file?.let {
                // Čekáme (max. pár sekund) na content:// URI z MediaStore; file:// by nešlo sdílet.
                val latch = CountDownLatch(1)
                var scanned: Uri? = null
                MediaScannerConnection.scanFile(context, arrayOf(it.absolutePath), arrayOf(target.kind.mime)) { _, uri ->
                    scanned = uri
                    latch.countDown()
                }
                latch.await(SCAN_TIMEOUT_S, TimeUnit.SECONDS)
                return scanned
            }
        }
        return null
    }

    fun discard(target: Target?) {
        if (target == null) return
        runQuietly { target.pfd?.close() }
        target.uri?.let { uri -> runQuietly { context.contentResolver.delete(uri, null, null) } }
        target.file?.let { file -> runQuietly { file.delete() } }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists()) return file
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "mp4")
        var n = 1
        while (file.exists()) {
            file = File(dir, "${base}_$n.$ext")
            n++
        }
        return file
    }

    private inline fun runQuietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Uvolnění zdroje selhalo.", e)
        }
    }

    companion object {
        private const val TAG = "OutputStore"
        private const val SCAN_TIMEOUT_S = 5L
        const val MIME_MP4 = "video/mp4"
        const val MIME_JPEG = "image/jpeg"
        const val RELATIVE_DIR = "Movies"
        const val SUBDIR = "FaceAnonymizer"
    }
}

/**
 * Úklid metadat ve výstupu (od 2.0) – Android adaptér pro [Mp4Metadata] a [JpegMetadata].
 * Volá se po dokončení MP4 (muxer.stop) a před zveřejněním v galerii. Selhání úklidu soubor nezahodí
 * (MediaMuxer polohu ani jiná osobní data nezapisuje), jen se zaloguje.
 */
object MetadataCleaner {
    private const val TAG = "OutputStore"

    /** pread/pwrite na deskriptoru (MediaStore soubor otevřený „rw“). */
    private class FdIo(private val fd: java.io.FileDescriptor) : RandomIo {
        override fun size(): Long = android.system.Os.fstat(fd).st_size

        override fun read(buf: java.nio.ByteBuffer, pos: Long): Int {
            var total = 0
            while (buf.hasRemaining()) {
                val n = android.system.Os.pread(fd, buf, pos + total)
                if (n <= 0) break
                total += n
            }
            return total
        }

        override fun write(buf: java.nio.ByteBuffer, pos: Long) {
            var at = pos
            while (buf.hasRemaining()) at += android.system.Os.pwrite(fd, buf, at)
        }
    }

    fun cleanVideo(context: Context, uri: Uri?, file: File?, openPfd: ParcelFileDescriptor? = null): Boolean =
        try {
            val report = when {
                file != null -> java.io.RandomAccessFile(file, "rw").use { raf -> Mp4Metadata.sanitize(ChannelIo(raf.channel)) }
                uri != null -> {
                    // Vlastní deskriptor (muxer mohl ten původní už zavřít).
                    val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: openPfd
                        ?: throw IOException("no descriptor")
                    try {
                        Mp4Metadata.sanitize(FdIo(pfd.fileDescriptor)).also { runCatching { pfd.fileDescriptor.sync() } }
                    } finally {
                        if (pfd !== openPfd) pfd.close()
                    }
                }
                else -> return false
            }
            Log.i(TAG, "MP4 metadata: ${report.hiddenBoxes} boxes hidden, ${report.clearedTimes} times cleared.")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Úklid metadat videa selhal.", e)
            false
        }
}

