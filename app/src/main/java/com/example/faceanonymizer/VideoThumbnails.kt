package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size

/**
 * Miniatura videa pro kartu s průběhem (od 2.0.2 bezpečněji):
 * - Android 10+: `ContentResolver.loadThumbnail` – dekóduje MediaProvider mimo náš proces (žádný libmedia_jni u nás),
 * - záloha: jedna instance MediaMetadataRetriever, uvolněná přesně jednou, jen s platnými rozměry,
 * - všechno pod [MediaNativeLock] (nepřekrývá se s otevíráním zdroje a kodeků ve službě) a se stopou v `thumb_trace.txt`.
 */
object VideoThumbnails {
    private const val TAG = "VideoThumbnails"
    private const val LOCK_TIMEOUT_MS = 8_000L

    fun load(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val trace = CrashReporter.thumbTrace(context)
        trace.begin("miniatura videa")
        var finished = false
        try {
            val bitmap = MediaNativeLock.tryRun(LOCK_TIMEOUT_MS) { loadLocked(context, uri, maxSide, trace) }
            finished = true
            return bitmap
        } finally {
            trace.end(finished)
        }
    }

    private fun loadLocked(context: Context, uri: Uri, maxSide: Int, trace: PipelineTrace): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            trace.stage("ContentResolver.loadThumbnail")
            try {
                return context.contentResolver.loadThumbnail(uri, Size(maxSide, maxSide), null)
            } catch (e: Exception) {
                Log.w(TAG, "loadThumbnail selhalo, zkouším MediaMetadataRetriever.", e)
            }
        }
        trace.stage("MediaMetadataRetriever.setDataSource")
        val retriever = MediaMetadataRetriever()
        val release = ReleaseOnce { retriever.release() }
        try {
            retriever.setDataSource(context, uri)
            trace.stage("MediaMetadataRetriever.getFrameAtTime")
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val size = ThumbMath.scaledSize(frame.width, frame.height, maxSide) ?: return null
            if (size.first == frame.width && size.second == frame.height) return frame
            val scaled = Bitmap.createScaledBitmap(frame, size.first, size.second, true)
            if (scaled !== frame) frame.recycle()
            return scaled
        } finally {
            release.release()
        }
    }
}
