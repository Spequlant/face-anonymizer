package com.example.faceanonymizer

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.util.Log

/**
 * Bezpečné vytváření MediaCodec (od 2.0.2): dotazy na seznam kodeků jsou ošetřené, kodek se vytvoří a spustí pod
 * [MediaNativeLock] a při selhání (výjimce) se zkusí další – nakonec softwarový kodek Googlu (c2.android.* / OMX.google.*).
 * Nativní pád hardwarového kodeku (MediaTek) tím sice zachytit nejde, ale po opakovaném pádu přepne [SafeMode] rovnou na software.
 */
object CodecFactory {
    private const val TAG = "CodecFactory"
    private const val LOCK_TIMEOUT_MS = 15_000L

    fun infos(mime: String, encoder: Boolean): List<MediaCodecInfo> = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            info.isEncoder == encoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    } catch (e: Throwable) {
        Log.w(TAG, "Seznam kodeků se nepodařilo načíst.", e)
        emptyList()
    }

    fun videoCapabilities(info: MediaCodecInfo, mime: String): MediaCodecInfo.VideoCapabilities? = try {
        info.getCapabilitiesForType(mime)?.videoCapabilities
    } catch (e: Throwable) {
        null
    }

    fun order(mime: String, encoder: Boolean, softwareOnly: Boolean, known: List<String>): List<String?> =
        CodecFallback.order(
            infos(mime, encoder).map { CodecFallback.Info(it.name, CodecFallback.isSoftwareName(it.name)) },
            softwareOnly,
            known,
        )

    /**
     * Vytvoří kodek, zavolá [setup] (configure + start) a vrátí ho. Při výjimce uvolní (právě jednou) a zkusí další.
     * [step] hlásí kroky do stopy zpracování. Když selžou všechny, vyhodí poslední výjimku.
     */
    fun open(
        mime: String,
        encoder: Boolean,
        softwareOnly: Boolean,
        known: List<String>,
        step: (String) -> Unit,
        setup: (MediaCodec) -> Unit,
    ): MediaCodec = MediaNativeLock.runAlways(LOCK_TIMEOUT_MS) {
        var last: Exception? = null
        for (name in order(mime, encoder, softwareOnly, known)) {
            var codec: MediaCodec? = null
            try {
                step("${if (encoder) "kodér" else "dekodér"} $mime: vytvoření ${name ?: "(výchozí)"}")
                codec = if (name == null) {
                    if (encoder) MediaCodec.createEncoderByType(mime) else MediaCodec.createDecoderByType(mime)
                } else {
                    MediaCodec.createByCodecName(name)
                }
                step("${if (encoder) "kodér" else "dekodér"} $mime: configure/start ${codec.name}")
                setup(codec)
                return@runAlways codec
            } catch (e: Exception) {
                Log.w(TAG, "Kodek ${name ?: "výchozí"} ($mime) selhal, zkouším další.", e)
                CrashReporter.recordCaught(null, "kodek ${name ?: "výchozí"} $mime", e)
                val failed = codec
                if (failed != null) {
                    val once = ReleaseOnce { failed.release() }
                    once.release()
                }
                last = e
            }
        }
        throw last ?: IllegalStateException("Žádný kodek pro $mime.")
    }
}
