package com.example.faceanonymizer

import kotlin.math.max
import kotlin.math.min

/**
 * Podržení oblastí textu mezi během OCR (OCR běží jen ~5× za sekundu). Oblast z posledního
 * výsledku platí [holdMs] ms; nový výsledek oblast obnoví (překrývající se oblasti se sloučí),
 * ale nepotvrzené staré oblasti dožijí do vypršení lhůty, aby výpadek jednoho běhu OCR
 * neodkryl text. Souřadnice jsou normalizované (0–1). Čistě JVM.
 */
class TextRegionHold(private val holdMs: Long = DEFAULT_HOLD_MS) {
    private class Entry(var rect: FloatRect, var lastSeenMs: Long)

    private val entries = ArrayList<Entry>()

    @Synchronized
    fun clear() {
        entries.clear()
    }

    /** Zapíše výsledek OCR z času [nowMs]. */
    @Synchronized
    fun update(nowMs: Long, rects: List<FloatRect>) {
        purge(nowMs)
        for (rect in rects) {
            val match = entries.firstOrNull { iou(it.rect, rect) >= MERGE_IOU }
            if (match != null) {
                match.rect = rect
                match.lastSeenMs = nowMs
            } else {
                entries += Entry(rect, nowMs)
            }
        }
    }

    /** Aktuálně platné oblasti. */
    @Synchronized
    fun active(nowMs: Long): List<FloatRect> {
        purge(nowMs)
        return entries.map { it.rect }
    }

    private fun purge(nowMs: Long) {
        // Čas šel zpět (restart kamery) → zahodit vše; jinak vypršení lhůty.
        if (entries.any { nowMs < it.lastSeenMs }) {
            entries.clear()
            return
        }
        entries.removeAll { nowMs - it.lastSeenMs > holdMs }
    }

    private fun iou(a: FloatRect, b: FloatRect): Float {
        val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
        val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val inter = ix * iy
        val union = a.width * a.height + b.width * b.height - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        const val DEFAULT_HOLD_MS = 500L
        const val MERGE_IOU = 0.3f
    }
}
