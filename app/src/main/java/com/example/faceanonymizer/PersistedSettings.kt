package com.example.faceanonymizer

/** Všechna nastavení, která se pamatují mezi spuštěními aplikace. */
data class PersistedSettings(
    val anonymization: AnonymizationSettings = AnonymizationSettings(),
    /** Nahrávat zvuk (výchozí vypnuto: synchronizace zvuku není ověřená na zařízení). */
    val audio: Boolean = false,
    val quality: RecordingQuality = RecordingQuality.HD720,
    val bitrate: BitratePreset = BitratePreset.MEDIUM,
    val frontCamera: Boolean = true,
    /** Co dělá velká spoušť (od 1.6): Foto, nebo Video. */
    val capture: CaptureMode = CaptureMode.PHOTO,
    /** Vlastní nastavení uložené při přepnutí na předvolbu (od 1.9; volba „Vlastní“ ho vrátí). */
    val custom: PersistedSettings? = null,
)

/**
 * Převod nastavení na prostou mapu (String → Boolean/Int/String) a zpět. Bez závislosti na Androidu,
 * takže jde otestovat na JVM; adaptér na SharedPreferences je v [SettingsStore].
 * Neznámé nebo poškozené hodnoty se nahradí výchozími (aplikace se nikdy nesmí zacyklit na špatném uložení).
 */
object SettingsCodec {
    const val K_MODE = "mode"
    const val K_TARGET = "target"
    const val K_INTENSITY = "intensity"
    const val K_COLOR = "color"
    const val K_SMOOTHING = "smoothing"
    const val K_TEXT_MODE = "text_mode"
    const val K_MASK_KIND = "mask_kind"
    const val K_MASK_EMOJI = "mask_emoji"
    const val K_MASK_PATH = "mask_path"
    const val K_SENSITIVITY = "sensitivity"
    const val K_AUDIO = "audio"
    const val K_QUALITY = "quality"
    const val K_BITRATE = "bitrate"
    const val K_FRONT = "front_camera"
    const val K_CAPTURE = "capture"
    const val K_WHOLE_BODY = "whole_body"
    const val K_VERIFY_PHOTO = "verify_photo"
    const val K_VERIFY_VIDEO = "verify_video"
    const val K_STRIP_METADATA = "strip_metadata"
    const val K_VOICE = "voice"
    const val K_COMPARE_PHOTO = "compare_photo"
    const val K_FOLLOW_EXCLUDED = "follow_excluded"

    /** Klíče, které patří do [AnonymizationSettings] (ne do nastavení kamery a záznamu). */
    val ANONYMIZATION_KEYS = setOf(
        K_MODE, K_TARGET, K_INTENSITY, K_COLOR, K_SMOOTHING, K_TEXT_MODE, K_MASK_KIND, K_MASK_EMOJI, K_MASK_PATH,
        K_SENSITIVITY, K_WHOLE_BODY, K_VERIFY_PHOTO, K_VERIFY_VIDEO, K_STRIP_METADATA, K_VOICE, K_COMPARE_PHOTO,
        K_FOLLOW_EXCLUDED,
    )

    /** Předpona klíčů uloženého vlastního nastavení ([PersistedSettings.custom], od 1.9). */
    const val CUSTOM_PREFIX = "custom."

    fun encode(p: PersistedSettings): Map<String, Any> {
        val a = p.anonymization
        val out = LinkedHashMap<String, Any>()
        out[K_MODE] = a.mode.name
        out[K_TARGET] = a.target.name
        out[K_INTENSITY] = a.intensity
        out[K_COLOR] = a.color
        out[K_SMOOTHING] = a.smoothing
        out[K_TEXT_MODE] = a.textMode.name
        out[K_MASK_KIND] = a.maskKind.name
        out[K_MASK_EMOJI] = a.maskEmoji
        a.maskImagePath?.let { out[K_MASK_PATH] = it }
        out[K_SENSITIVITY] = a.sensitivity.name
        out[K_WHOLE_BODY] = a.wholeBody
        out[K_VERIFY_PHOTO] = a.verifyPhoto
        out[K_VERIFY_VIDEO] = a.verifyVideo
        out[K_STRIP_METADATA] = a.stripMetadata
        out[K_VOICE] = a.voice.name
        out[K_COMPARE_PHOTO] = a.comparePhoto
        out[K_FOLLOW_EXCLUDED] = a.followExcluded
        out[K_AUDIO] = p.audio
        out[K_QUALITY] = p.quality.name
        out[K_BITRATE] = p.bitrate.name
        out[K_FRONT] = p.frontCamera
        out[K_CAPTURE] = p.capture.name
        p.custom?.let { c -> for ((k, v) in encode(c.copy(custom = null))) out[CUSTOM_PREFIX + k] = v }
        return out
    }

    fun decode(map: Map<String, *>): PersistedSettings {
        val d = AnonymizationSettings()
        val anonymization = AnonymizationSettings(
            mode = enumOf(map[K_MODE], d.mode),
            target = enumOf(map[K_TARGET], d.target),
            intensity = (map[K_INTENSITY] as? Int ?: d.intensity).coerceIn(0, 100),
            color = map[K_COLOR] as? Int ?: d.color,
            smoothing = map[K_SMOOTHING] as? Boolean ?: d.smoothing,
            textMode = enumOf(map[K_TEXT_MODE], d.textMode),
            maskKind = enumOf(map[K_MASK_KIND], d.maskKind),
            maskEmoji = MaskSet.sanitize(map[K_MASK_EMOJI] as? String),
            maskImagePath = (map[K_MASK_PATH] as? String)?.takeIf { it.isNotBlank() },
            sensitivity = enumOf(map[K_SENSITIVITY], d.sensitivity),
            wholeBody = map[K_WHOLE_BODY] as? Boolean ?: d.wholeBody,
            verifyPhoto = map[K_VERIFY_PHOTO] as? Boolean ?: d.verifyPhoto,
            verifyVideo = map[K_VERIFY_VIDEO] as? Boolean ?: d.verifyVideo,
            stripMetadata = map[K_STRIP_METADATA] as? Boolean ?: d.stripMetadata,
            voice = enumOf(map[K_VOICE], d.voice),
            comparePhoto = map[K_COMPARE_PHOTO] as? Boolean ?: d.comparePhoto,
            followExcluded = map[K_FOLLOW_EXCLUDED] as? Boolean ?: d.followExcluded,
        )
        val p = PersistedSettings()
        return PersistedSettings(
            anonymization = anonymization,
            audio = map[K_AUDIO] as? Boolean ?: p.audio,
            quality = enumOf(map[K_QUALITY], p.quality),
            bitrate = enumOf(map[K_BITRATE], p.bitrate),
            frontCamera = map[K_FRONT] as? Boolean ?: p.frontCamera,
            capture = enumOf(map[K_CAPTURE], p.capture),
            custom = decodeCustom(map),
        )
    }

    private fun decodeCustom(map: Map<String, *>): PersistedSettings? {
        val inner = map.filterKeys { it.startsWith(CUSTOM_PREFIX) }.mapKeys { it.key.removePrefix(CUSTOM_PREFIX) }
        return if (inner.isEmpty()) null else decode(inner).copy(custom = null)
    }

    private inline fun <reified E : Enum<E>> enumOf(value: Any?, default: E): E =
        (value as? String)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
}

/**
 * Nastavení anonymizace jako jeden řádek textu (od 2.0): předání službě, dávce a záznamu v historii.
 * Formát `klíč=typHodnota` oddělený čárkami; typ b/i/s, text je URL-kódovaný. Neznámé klíče se ignorují.
 */
object SettingsLine {
    fun encode(a: AnonymizationSettings): String =
        SettingsCodec.encode(PersistedSettings(anonymization = a))
            .filterKeys { it in SettingsCodec.ANONYMIZATION_KEYS }
            .entries.joinToString(",") { (k, v) ->
                k + "=" + when (v) {
                    is Boolean -> "b" + (if (v) 1 else 0)
                    is Int -> "i$v"
                    else -> "s" + java.net.URLEncoder.encode(v.toString(), "UTF-8")
                }
            }

    fun decode(line: String?): AnonymizationSettings {
        if (line.isNullOrBlank()) return AnonymizationSettings()
        val map = HashMap<String, Any>()
        for (part in line.split(',')) {
            val eq = part.indexOf('=')
            if (eq <= 0 || eq + 1 >= part.length) continue
            val key = part.substring(0, eq)
            val raw = part.substring(eq + 2)
            val value: Any? = when (part[eq + 1]) {
                'b' -> raw == "1"
                'i' -> raw.toIntOrNull()
                's' -> runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()
                else -> null
            }
            if (value != null) map[key] = value
        }
        return SettingsCodec.decode(map).anonymization
    }
}
