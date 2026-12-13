package com.example.faceanonymizer

/**
 * Čistá (JVM) matematika otočení a zrcadlení snímku z kamery do vzpřímené podoby.
 * Matice je řádková [a b tx; c d ty; 0 0 1] (pořadí `android.graphics.Matrix.setValues`),
 * převádí pixel zdroje na pixel výsledku a obsahuje posun do kladného kvadrantu.
 */
object FrameOrientation {
    /** Rozměry po otočení o [rotationDegrees] (po směru hodinových ručiček). */
    fun outputSize(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (normalize(rotationDegrees) % 180 == 90) height to width else width to height

    fun normalize(rotationDegrees: Int): Int = ((rotationDegrees % 360) + 360) % 360

    /**
     * Otočení po směru hodin (osa y dolů), poté volitelně vodorovné zrcadlení
     * (u přední kamery, aby snímek odpovídal náhledu).
     */
    fun matrix(width: Int, height: Int, rotationDegrees: Int, mirror: Boolean): FloatArray {
        val rotation = normalize(rotationDegrees)
        val cos = when (rotation) { 0 -> 1f; 180 -> -1f; else -> 0f }
        val sin = when (rotation) { 90 -> 1f; 270 -> -1f; else -> 0f }
        val (outW, _) = outputSize(width, height, rotation)

        // x' = cos·x − sin·y ; y' = sin·x + cos·y, pak posun, aby rohy ležely v kladném kvadrantu.
        val xs = floatArrayOf(0f, width.toFloat())
        val ys = floatArrayOf(0f, height.toFloat())
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        for (x in xs) {
            for (y in ys) {
                minX = minOf(minX, cos * x - sin * y)
                minY = minOf(minY, sin * x + cos * y)
            }
        }
        var a = cos
        var b = -sin
        var tx = -minX
        val c = sin
        val d = cos
        val ty = -minY
        if (mirror) {
            a = -a
            b = -b
            tx = outW - tx
        }
        return floatArrayOf(a, b, tx, c, d, ty, 0f, 0f, 1f)
    }

    fun map(matrix: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        (matrix[0] * x + matrix[1] * y + matrix[2]) to (matrix[3] * x + matrix[4] * y + matrix[5])
}
