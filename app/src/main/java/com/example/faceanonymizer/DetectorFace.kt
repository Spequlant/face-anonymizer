package com.example.faceanonymizer

/**
 * Obličej nalezený doplňkovým detektorem (MediaPipe Face Detector, BlazeFace short-range).
 *
 * [rect] je v NORMALIZOVANÝCH souřadnicích 0–1 (stejný typ jako pixelový [FloatRect], jen s jiným
 * měřítkem). [eyeA] a [eyeB] jsou klíčové body očí z detektoru (pokud je model vrátil); v pohledu
 * z boku bývají nespolehlivé, proto se před použitím ověřují ([PseudoFace.fromDetector]).
 */
data class DetectorFace(
    val rect: FloatRect,
    val score: Float,
    val eyeA: NormPoint? = null,
    val eyeB: NormPoint? = null,
) {
    fun withoutEyes(): DetectorFace = copy(eyeA = null, eyeB = null)
}

/**
 * Citlivost detekce obličejů. „Vysoká“ (výchozí, kvůli soukromí) snižuje prahy landmarkeru
 * i detektoru a pouští doplňkový detektor na každém snímku; „Normální“ je šetrnější k výkonu
 * a k falešným poplachům (detektor jen na každém 2. snímku, výsledek se přenáší dál).
 */
enum class DetectionSensitivity(
    val landmarkerDetection: Float,
    val landmarkerPresence: Float,
    val landmarkerTracking: Float,
    val detectorThreshold: Float,
    val detectorEveryNth: Int,
    /** Práh detektoru osob pro režim „Celá postava“ (od 1.7). */
    val personThreshold: Float,
    /** Detektor osob běží na každém n-tém snímku (mezitím drží [PersonTracker]). */
    val personEveryNth: Int,
    /**
     * Nejnižší skóre boxu doplňkového detektoru, který není potvrzený landmarkerem (od 1.7.1, [SecondaryFaceGate]).
     * Model běží s nižším prahem, ale slabší boxy se zahodí (v 1.7.0 se bral každý box od 0,2 → falešné obří masky).
     */
    val secondaryMinScore: Float,
) {
    NORMAL(0.5f, 0.5f, 0.5f, 0.4f, 2, 0.45f, 3, 0.50f),
    HIGH(0.3f, 0.3f, 0.4f, 0.2f, 1, 0.30f, 2, 0.35f),
    ;

    companion object {
        val DEFAULT = HIGH

        fun fromName(name: String?): DetectionSensitivity =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * Rozhoduje, na kterém snímku se detektor spustí, a přenáší poslední výsledek na snímky bez běhu
 * (krátce, aby tvář nezmizela, ale ani nezůstala navěky). Čistá logika bez Androidu.
 */
class DetectorScheduler(
    private val everyNth: Int,
    private val carryMs: Long = DEFAULT_CARRY_MS,
) {
    private var counter = 0L
    private var lastTimestampMs = Long.MIN_VALUE
    private var last: List<DetectorFace> = emptyList()

    /** True, když se má detektor pustit na tomto (dalším) snímku. První snímek vždy. */
    fun shouldRun(): Boolean {
        val run = everyNth <= 1 || counter % everyNth == 0L
        counter++
        return run
    }

    fun record(timestampMs: Long, faces: List<DetectorFace>) {
        lastTimestampMs = timestampMs
        last = faces
    }

    /** Poslední výsledek, pokud není starší než [carryMs]. */
    fun carried(timestampMs: Long): List<DetectorFace> =
        if (lastTimestampMs != Long.MIN_VALUE && timestampMs - lastTimestampMs in 0..carryMs) last else emptyList()

    fun reset() {
        counter = 0
        lastTimestampMs = Long.MIN_VALUE
        last = emptyList()
    }

    companion object {
        const val DEFAULT_CARRY_MS = 200L
    }
}
