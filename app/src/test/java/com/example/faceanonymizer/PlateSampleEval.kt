package com.example.faceanonymizer

import java.io.DataInputStream
import java.io.File
import org.junit.Test

/**
 * Volitelné měření [PlateHeuristic] na složce snímků (-PplateSamples=/cesta). Bez vlastnosti se nic neděje.
 * Snímky jsou syrové ARGB soubory `*.argb` (int šířka, int výška, pak ARGB po řádcích, big-endian), zmenšené
 * na šířku [PlateHeuristic.WORK_WIDTH] – JVM testy nemají dekodér JPEG z Androidu. Výsledky zapíše do
 * `plates-result.tsv`; vyhodnocení (správně / falešně / minuto) se dělá ručně nad vykreslenými boxy.
 */
class PlateSampleEval {
    @Test
    fun evaluateSamplesWhenConfigured() {
        val dir = System.getProperty("plateSamples")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        val out = StringBuilder()
        dir.listFiles { f -> f.extension == "argb" }?.sorted()?.forEach { file ->
            DataInputStream(file.inputStream().buffered()).use { input ->
                val w = input.readInt()
                val h = input.readInt()
                val argb = IntArray(w * h) { input.readInt() }
                val name = file.nameWithoutExtension
                PlateHeuristic.debugReject = { b, why ->
                    out.append("$name\t!\t${b[0] / w.toFloat()}\t${b[1] / h.toFloat()}\t${(b[2] + 1) / w.toFloat()}\t${(b[3] + 1) / h.toFloat()}\t$why\n")
                }
                val t0 = System.nanoTime()
                val found = PlateHeuristic.detect(argb, w, h)
                val ms = (System.nanoTime() - t0) / 1e6
                for (c in found) {
                    out.append("${file.nameWithoutExtension}\t${c.rect.left}\t${c.rect.top}\t${c.rect.right}\t${c.rect.bottom}\t${c.score}\t${c.euStrip}\n")
                }
                PlateHeuristic.debugReject = null
                out.append("${file.nameWithoutExtension}\t#\t$ms\n")
            }
        }
        File(dir, "plates-result.tsv").writeText(out.toString())
    }
}
