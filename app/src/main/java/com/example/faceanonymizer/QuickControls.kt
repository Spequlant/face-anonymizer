package com.example.faceanonymizer

import java.util.Locale

/** Které rychlé ovladače se ukážou nad karuselem pro vybraný režim (ostatní se skryjí). */
data class QuickControlsVisibility(
    val target: Boolean,
    val intensity: Boolean,
    val color: Boolean,
    val mask: Boolean,
) {
    /** Je vidět aspoň jeden ovladač? Jinak se celá karta skryje. */
    val any: Boolean get() = target || intensity || color || mask

    val count: Int get() = listOf(target, intensity, color, mask).count { it }
}

/** Čistá logika uživatelského rozhraní (bez Androidu, testovaná na JVM). */
object QuickControls {
    /** Pořadí režimů v karuselu: od nejběžnějších po „Žádný“ (surový obraz) na konci. */
    val CAROUSEL_ORDER: List<AnonymizationMode> = listOf(
        AnonymizationMode.BLUR,
        AnonymizationMode.PIXELATE,
        AnonymizationMode.BLACKOUT,
        AnonymizationMode.EYE_BAR,
        AnonymizationMode.SOLID_COLOR,
        AnonymizationMode.OVAL_BLUR,
        AnonymizationMode.EMOJI,
        AnonymizationMode.MASK_IMAGE,
        AnonymizationMode.GLITCH,
        AnonymizationMode.NONE,
    )

    fun forMode(mode: AnonymizationMode): QuickControlsVisibility =
        QuickControlsVisibility(
            target = mode.usesTarget,
            intensity = mode.usesIntensity,
            color = mode.usesColor,
            mask = mode == AnonymizationMode.MASK_IMAGE,
        )

    /** Pořadí karty v karuselu; neznámý režim (nemělo by nastat) = první. */
    fun carouselIndex(mode: AnonymizationMode): Int = CAROUSEL_ORDER.indexOf(mode).coerceAtLeast(0)
}

/** Co dělá velké tlačítko spouště. */
enum class CaptureMode {
    PHOTO,
    VIDEO,
    ;

    companion object {
        fun fromName(name: String?): CaptureMode = entries.firstOrNull { it.name == name } ?: PHOTO
    }
}

enum class ShutterAction {
    TAKE_PHOTO,
    START_RECORDING,
    STOP_RECORDING,
    NONE,
}

/** Vzhled spouště: velikost vnitřního kruhu, zaoblení a barva (bílá = foto, červená = video). */
data class ShutterStyle(val innerScale: Float, val cornerFraction: Float, val red: Boolean)

object Shutter {
    /**
     * Akce po klepnutí na spoušť. Při nahrávání vždy zastaví (bez ohledu na zvolený typ),
     * při ukládání nahrávky ani při zpracování videa z galerie neudělá nic.
     */
    fun action(
        mode: CaptureMode,
        recording: Boolean,
        finalizing: Boolean,
        offlineActive: Boolean,
    ): ShutterAction = when {
        recording -> ShutterAction.STOP_RECORDING
        finalizing || offlineActive -> ShutterAction.NONE
        mode == CaptureMode.PHOTO -> ShutterAction.TAKE_PHOTO
        else -> ShutterAction.START_RECORDING
    }

    /** Spoušť je použitelná, jen když je kamera připravená (nebo se právě nahrává – kvůli zastavení). */
    fun enabled(
        mode: CaptureMode,
        recording: Boolean,
        finalizing: Boolean,
        offlineActive: Boolean,
        cameraReady: Boolean,
    ): Boolean = when (action(mode, recording, finalizing, offlineActive)) {
        ShutterAction.STOP_RECORDING -> true
        ShutterAction.NONE -> false
        else -> cameraReady
    }

    fun style(mode: CaptureMode, recording: Boolean): ShutterStyle = when {
        recording -> ShutterStyle(innerScale = 0.5f, cornerFraction = 0.22f, red = true)
        mode == CaptureMode.VIDEO -> ShutterStyle(innerScale = 1f, cornerFraction = 0.5f, red = true)
        else -> ShutterStyle(innerScale = 1f, cornerFraction = 0.5f, red = false)
    }

    /** Přepínač Foto / Video a výběr videa z galerie jdou měnit jen mimo nahrávání, ukládání a zpracování. */
    fun canChangeCaptureMode(recording: Boolean, finalizing: Boolean): Boolean = !recording && !finalizing
}

/** Text stavové kapsle (čas nahrávání, počty). Čistá funkce kvůli testům. */
object StatusFormat {
    fun timer(elapsedMs: Long): String {
        val seconds = (elapsedMs / 1000L).coerceAtLeast(0L).toInt()
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}
