package com.example.faceanonymizer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max

/** Proč se import vlastní masky nepovedl (pro konkrétní hlášku a záznam v logu). */
enum class MaskImportError {
    /** URI šlo otevřít, nebo zkopírování bytů selhalo. */
    OPEN,

    /** Soubor se zkopíroval, ale dekodér ho nerozpoznal. */
    DECODE,

    /** Bitmapu se nepodařilo uložit jako PNG. */
    WRITE,

    /** Obrázek je moc velký na dostupnou paměť. */
    MEMORY,
}

/** Výsledek [MaskStore.importImage]. */
sealed class MaskImportResult {
    data class Ok(val path: String) : MaskImportResult()
    data class Failed(val error: MaskImportError, val cause: Throwable? = null) : MaskImportResult()
}

/**
 * Zkopíruje obrázek masky vybraný v galerii do souborů aplikace.
 *
 * Nejdřív se celý obsah URI zapíše do interního souboru (jedno otevření proudu,
 * žádné `mark`/`reset`, oprávnění k URI po zkopírování už není potřeba).
 * Teprve z tohoto souboru se dekóduje: na API 28+ [ImageDecoder] (JPEG, PNG, WebP, HEIC,
 * EXIF otočení samo), jinak [BitmapFactory] s [BitmapFactory.Options.inSampleSize] a EXIF ručně.
 */
object MaskStore {
    const val TAG = "FaceAnonymizer.Mask"
    const val MAX_SIDE = 1024
    private const val DIR = "mask"

    fun importImage(context: Context, uri: Uri): MaskImportResult {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val raw = File(dir, "import_${System.currentTimeMillis()}.bin")
        try {
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: return MaskImportResult.Failed(
                        MaskImportError.OPEN,
                        IOException("openInputStream vrátil null pro $uri"),
                    )
                input.use { copyStreamToFile(it, raw) }
                if (raw.length() == 0L) {
                    return MaskImportResult.Failed(
                        MaskImportError.OPEN,
                        IOException("zkopírovaný soubor je prázdný: $uri"),
                    )
                }
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Nedostatek paměti při kopírování masky z $uri", e)
                return MaskImportResult.Failed(MaskImportError.MEMORY, e)
            } catch (e: Exception) {
                Log.e(TAG, "Nepodařilo se zkopírovat masku z $uri", e)
                return MaskImportResult.Failed(MaskImportError.OPEN, e)
            }

            val bitmap = try {
                decodeMask(raw)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Nedostatek paměti při dekódování masky z $uri", e)
                return MaskImportResult.Failed(MaskImportError.MEMORY, e)
            } catch (e: Exception) {
                Log.e(TAG, "Nepodařilo se dekódovat masku z $uri", e)
                return MaskImportResult.Failed(MaskImportError.DECODE, e)
            }
            if (bitmap == null) {
                Log.e(TAG, "Dekodér vrátil null pro masku z $uri (soubor ${raw.length()} B)")
                return MaskImportResult.Failed(
                    MaskImportError.DECODE,
                    IOException("dekodér vrátil null (${raw.length()} B)"),
                )
            }

            val target = File(dir, "mask_${System.currentTimeMillis()}.png")
            try {
                FileOutputStream(target).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IOException("PNG encoding failed")
                    }
                }
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Nedostatek paměti při ukládání masky", e)
                target.delete()
                return MaskImportResult.Failed(MaskImportError.MEMORY, e)
            } catch (e: Exception) {
                Log.e(TAG, "Nepodařilo se uložit masku do ${target.absolutePath}", e)
                target.delete()
                return MaskImportResult.Failed(MaskImportError.WRITE, e)
            } finally {
                bitmap.recycle()
            }

            dir.listFiles()
                ?.filter { it.name.startsWith("mask_") && it != target }
                ?.forEach { it.delete() }
            return MaskImportResult.Ok(target.absolutePath)
        } finally {
            raw.delete()
        }
    }

    /** Zda soubor s maskou ještě existuje. */
    fun exists(path: String?): Boolean = path != null && File(path).isFile

    @StringRes
    fun messageRes(error: MaskImportError): Int = when (error) {
        MaskImportError.OPEN -> R.string.mask_pick_failed_open
        MaskImportError.DECODE -> R.string.mask_pick_failed_decode
        MaskImportError.WRITE -> R.string.mask_pick_failed_write
        MaskImportError.MEMORY -> R.string.mask_pick_failed_memory
    }

    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1
        var sample = 1
        while (max(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** Cílové rozměry tak, aby delší strana nepřesáhla [maxSide]. */
    fun targetSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        if (width <= 0 || height <= 0) return 1 to 1
        if (longSide <= maxSide) return width to height
        val scale = maxSide / longSide.toFloat()
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    /**
     * Rozměry z [BitmapFactory.Options] po běhu s `inJustDecodeBounds = true`.
     * Samotné [BitmapFactory.decodeFile] / `decodeStream` v tomto režimu vrací vždy `null`,
     * i když se rozměry načetly — na ten návratový kód se nesmí navázat `?: return null`.
     */
    fun boundsValid(outWidth: Int, outHeight: Int): Boolean = outWidth > 0 && outHeight > 0

    /** Zkopíruje celý proud do souboru (bez spoléhání na mark/reset). */
    fun copyStreamToFile(input: InputStream, target: File): Long {
        FileOutputStream(target).use { out -> input.copyTo(out) }
        return target.length()
    }

    internal fun decodeMask(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val decoded = decodeWithImageDecoder(file)
                if (decoded != null) return decoded
                Log.w(TAG, "ImageDecoder vrátil null, zkouším BitmapFactory")
            } catch (e: OutOfMemoryError) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ImageDecoder selhal, zkouším BitmapFactory", e)
            }
        }
        return decodeWithBitmapFactory(file)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(file: File): Bitmap? {
        val source = ImageDecoder.createSource(file)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (tw, th) = targetSize(info.size.width, info.size.height, MAX_SIDE)
            if (tw != info.size.width || th != info.size.height) {
                decoder.setTargetSize(tw, th)
            }
            // HARDWARE bitmapu nelze spolehlivě zkomprimovat do PNG.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            bitmap.recycle()
            return null
        }
        // ImageDecoder už aplikuje EXIF otočení.
        val scaled = limitSide(bitmap, MAX_SIDE)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun decodeWithBitmapFactory(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Nesmí se psát `decodeFile(...) ?: return null` — při pouhém čtení mezí je výsledek vždy null.
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (!boundsValid(bounds.outWidth, bounds.outHeight)) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_SIDE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        val orientation = try {
            ExifInterface(file).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val upright = applyOrientation(decoded, orientation)
        val scaled = limitSide(upright, MAX_SIDE)
        if (upright !== decoded && upright !== scaled) upright.recycle()
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    internal fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    internal fun limitSide(bitmap: Bitmap, maxSide: Int): Bitmap {
        val (w, h) = targetSize(bitmap.width, bitmap.height, maxSide)
        if (w == bitmap.width && h == bitmap.height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }
}
