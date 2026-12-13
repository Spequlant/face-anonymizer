package com.example.faceanonymizer

/**
 * Předpověď polohy a rozšíření oblastí podle rychlosti tváře.
 * Rychlosti jsou v normalizovaných jednotkách snímku za sekundu.
 */
object MotionPrediction {
    /** Strop předpovědi ≈ 3 snímky při 30 FPS. */
    const val MAX_LEAD_MS = 100L

    /** Přibližná prodleva mezi výsledkem a vykreslením na obrazovce. */
    const val RENDER_LATENCY_MS = 16L

    /** Pod touto rychlostí se tvář považuje za stojící (potlačí chvění v klidu). */
    const val VELOCITY_DEADZONE = 0.03f

    /** Kolik procent oblast naroste na jednotku rychlosti nad mrtvou zónou. */
    const val PAD_GAIN = 0.20f

    /** Maximální zvětšení oblasti z rychlosti (0,25 = +25 %). */
    const val MAX_PAD = 0.25f

    /** Maximální posun předpovědi (podíl rozměru snímku). */
    const val MAX_SHIFT = 0.12f

    /** O jak dlouho dopředu předpovídat, když výsledek doběhl se stářím [resultAgeMs]. */
    fun leadMs(resultAgeMs: Long): Long = (resultAgeMs + RENDER_LATENCY_MS).coerceIn(0L, MAX_LEAD_MS)

    /** Posun (normalizovaný) za [leadMs] při rychlosti [velocity]. */
    fun shift(velocity: Float, leadMs: Long): Float =
        (velocity * leadMs / 1000f).coerceIn(-MAX_SHIFT, MAX_SHIFT)

    /** Relativní zvětšení oblasti (0…[MAX_PAD]) podle rychlosti. */
    fun velocityPad(speed: Float): Float =
        ((speed - VELOCITY_DEADZONE).coerceAtLeast(0f) * PAD_GAIN).coerceAtMost(MAX_PAD)
}
