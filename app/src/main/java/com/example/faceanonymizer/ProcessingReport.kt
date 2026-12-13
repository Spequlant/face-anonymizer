package com.example.faceanonymizer

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** Co je na úseku videa podezřelé (od 2.1). */
enum class RiskKind {
    /** Tvář našel jen doplňkový detektor s nízkou jistotou (mohla by být falešná, nebo naopak jistě tvář). */
    WEAK_DETECTION,

    /** Tvář se přestala detekovat a kryla se jen z paměti trackeru (poloha mohla ujet). */
    HELD_FACE,

    /** Tvář zmizela uprostřed záběru (neodešla přes okraj) – mohla zůstat nedetekovaná. */
    VANISHED,

    /** Tvář zůstala odkrytá jen proto, že vypadala jako vybraná („Sledovat vyřazené tváře“) – ověřte ji. */
    INFERRED_EXCLUSION,

    /** Tvář, kterou uživatel sám vyřadil z anonymizace (jen informace, aby bylo vidět, co zůstalo odkryté). */
    USER_EXCLUDED,
}

/** Závažnost úseku; [INFO] se do „k ověření“ nepočítá. */
enum class Severity { INFO, REVIEW, HIGH }

/** Jedna sledovaná tvář v jednom snímku (vstup [ReportBuilder]). */
data class TrackObs(
    val id: Int,
    /** Tvář se v tomto snímku nedetekovala a drží se z paměti trackeru. */
    val held: Boolean,
    /** Střed tváře, normalizovaně 0–1. */
    val centerX: Float,
    val centerY: Float,
    /** Vyřazená uživatelem (ručně nebo „Jen já“) – nezakrývá se. */
    val excluded: Boolean = false,
    /** Vyřazená automaticky podle podobnosti ([ExclusionBinder] s následováním). */
    val inferred: Boolean = false,
)

/** Pozorování jednoho zpracovaného snímku. */
data class FrameObs(
    val tsMs: Long,
    val tracks: List<TrackObs>,
    /** Skóre nálezů, které našel jen doplňkový detektor a jsou pod hranicí „jisté tváře“. */
    val weakScores: List<Float> = emptyList(),
)

/** Souvislý úsek videa [startMs]–[endMs] s jedním druhem rizika. */
data class ReportSegment(val kind: RiskKind, val startMs: Long, val endMs: Long, val severity: Severity) {
    val durationMs: Long get() = max(0L, endMs - startMs)
}

/**
 * Souhrn zpracování videa s důkazem: kolik tváří se našlo a které úseky stojí za kontrolu (od 2.1).
 * Není to záruka – jen seznam míst, kde si automatika nebyla jistá.
 */
data class ProcessingReport(
    val frames: Int,
    val framesWithFaces: Int,
    val faceTracks: Int,
    val segments: List<ReportSegment>,
) {
    /** Úseky k ověření (bez informativních). */
    val reviewSegments: List<ReportSegment> get() = segments.filter { it.severity >= Severity.REVIEW }

    val clean: Boolean get() = reviewSegments.isEmpty()

    /** Čas prvního úseku k ověření v ms, nebo null. */
    val firstReviewMs: Long? get() = reviewSegments.minOfOrNull { it.startMs }

    val highCount: Int get() = segments.count { it.severity == Severity.HIGH }

    /** Nejbližší úsek k ověření začínající po [afterMs] (pro „Další“); null = už žádný. */
    fun nextReviewAfter(afterMs: Long): ReportSegment? =
        reviewSegments.filter { it.startMs > afterMs }.minByOrNull { it.startMs }

    companion object {
        val EMPTY = ProcessingReport(0, 0, 0, emptyList())

        /** Čas jako m:ss (nebo h:mm:ss). */
        fun formatTime(ms: Long): String {
            val total = max(0L, ms) / 1000L
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
        }
    }
}

/**
 * Skládá [ProcessingReport] ze snímků ([add]) – čistě JVM, bez Androidu.
 *
 * Pravidla (každé je konzervativní: raději úsek navíc než přehlédnutá tvář):
 * - podržená tvář ≥ [HELD_MIN_MS] → [RiskKind.HELD_FACE];
 * - tvář, která byla viditelná ≥ [MIN_TRACK_MS] a zmizela mimo okrajové pásmo [EDGE_BAND], a do [REAPPEAR_MS]
 *   se nikde poblíž neobjevila nová → [RiskKind.VANISHED] (od posledního spatření);
 * - slabý nález doplňkového detektoru → [RiskKind.WEAK_DETECTION];
 * - automaticky vyřazená tvář → [RiskKind.INFERRED_EXCLUSION] (vysoká závažnost), ručně vyřazená → informace.
 * Úseky stejného druhu s mezerou ≤ [MERGE_GAP_MS] se spojí.
 */
class ReportBuilder {
    private class Seen(var firstMs: Long, var lastFreshMs: Long, var cx: Float, var cy: Float, var excluded: Boolean)

    private class Pending(val id: Int, val lastFreshMs: Long, val cx: Float, val cy: Float, val deadlineMs: Long)

    private class Open(var start: Long, var last: Long, val severity: Severity)

    private val seen = HashMap<Int, Seen>()
    private val previousIds = HashSet<Int>()
    private val heldSince = HashMap<Int, Long>()
    private val pending = ArrayList<Pending>()
    private val open = HashMap<RiskKind, Open>()
    private val done = ArrayList<ReportSegment>()
    private var frames = 0
    private var framesWithFaces = 0
    private val everSeen = HashSet<Int>()

    fun add(obs: FrameObs) {
        frames++
        val ts = obs.tsMs
        val currentIds = obs.tracks.mapTo(HashSet()) { it.id }
        if (obs.tracks.any { !it.held }) framesWithFaces++

        // Nejdřív stopy, které právě zmizely (aby je nová stopa ve stejném snímku mohla „vyřešit“).
        for (id in previousIds) {
            if (id in currentIds) continue
            heldSince.remove(id)
            val s = seen[id] ?: continue
            val visibleMs = s.lastFreshMs - s.firstMs
            val inEdge = s.cx < EDGE_BAND || s.cx > 1f - EDGE_BAND || s.cy < EDGE_BAND || s.cy > 1f - EDGE_BAND
            if (!s.excluded && !inEdge && visibleMs >= MIN_TRACK_MS) {
                pending += Pending(id, s.lastFreshMs, s.cx, s.cy, ts + REAPPEAR_MS)
            }
            seen.remove(id)
        }
        previousIds.clear()
        previousIds.addAll(currentIds)

        for (t in obs.tracks) {
            if (everSeen.add(t.id)) resolvePending(t, ts)
            val s = seen.getOrPut(t.id) { Seen(ts, ts, t.centerX, t.centerY, t.excluded) }
            s.excluded = t.excluded
            if (!t.held) {
                s.lastFreshMs = ts
                s.cx = t.centerX
                s.cy = t.centerY
            }
            when {
                t.inferred -> mark(RiskKind.INFERRED_EXCLUSION, Severity.HIGH, ts)
                t.excluded -> mark(RiskKind.USER_EXCLUDED, Severity.INFO, ts)
                t.held -> {
                    val since = heldSince.getOrPut(t.id) { ts }
                    if (ts - since >= HELD_MIN_MS) mark(RiskKind.HELD_FACE, Severity.REVIEW, ts)
                }
                else -> heldSince.remove(t.id)
            }
        }
        if (obs.weakScores.isNotEmpty()) mark(RiskKind.WEAK_DETECTION, Severity.REVIEW, ts)
        flushPending(ts)
    }

    /** Nová stopa poblíž čerstvě ztracené = tatáž tvář s novým id, žádné riziko. */
    private fun resolvePending(t: TrackObs, ts: Long) {
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (ts <= p.deadlineMs && abs(t.centerX - p.cx) <= REAPPEAR_DIST && abs(t.centerY - p.cy) <= REAPPEAR_DIST) {
                it.remove()
                return
            }
        }
    }

    private fun flushPending(ts: Long) {
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (ts > p.deadlineMs) {
                // Úsek od posledního jistého spatření do vypršení lhůty.
                mark(RiskKind.VANISHED, Severity.REVIEW, p.lastFreshMs)
                mark(RiskKind.VANISHED, Severity.REVIEW, p.lastFreshMs + (VANISH_SPAN_MS))
                it.remove()
            }
        }
    }

    private fun mark(kind: RiskKind, severity: Severity, ts: Long) {
        val o = open[kind]
        if (o != null && ts >= o.start && ts - o.last <= MERGE_GAP_MS) {
            o.last = max(o.last, ts)
            return
        }
        if (o != null) done += ReportSegment(kind, o.start, o.last, o.severity)
        open[kind] = Open(ts, ts, severity)
    }

    fun build(): ProcessingReport {
        // Čekající zmizení na konci videa: tvář zmizela mimo okraj a video skončilo → také k ověření.
        for (p in pending) {
            mark(RiskKind.VANISHED, Severity.REVIEW, p.lastFreshMs)
            mark(RiskKind.VANISHED, Severity.REVIEW, p.lastFreshMs + VANISH_SPAN_MS)
        }
        pending.clear()
        val all = ArrayList(done)
        for ((kind, o) in open) all += ReportSegment(kind, o.start, o.last, o.severity)
        // Segmenty stejného druhu z různých „vln“ mohou být seřazeny špatně → sjednotit a seřadit.
        val merged = mergeSameKind(all)
        return ProcessingReport(frames, framesWithFaces, everSeen.size, merged.sortedWith(compareBy({ it.startMs }, { it.kind.ordinal })))
    }

    private fun mergeSameKind(list: List<ReportSegment>): List<ReportSegment> {
        val out = ArrayList<ReportSegment>()
        for ((_, group) in list.groupBy { it.kind }) {
            var cur: ReportSegment? = null
            for (s in group.sortedBy { it.startMs }) {
                val c = cur
                cur = if (c != null && s.startMs - c.endMs <= MERGE_GAP_MS) {
                    ReportSegment(c.kind, c.startMs, max(c.endMs, s.endMs), maxOf(c.severity, s.severity))
                } else {
                    if (c != null) out += c
                    s
                }
            }
            cur?.let { out += it }
        }
        return out
    }

    companion object {
        /** Podržená tvář kratší než tohle je běžné probliknutí detektoru, ne důvod ke kontrole. */
        const val HELD_MIN_MS = 250L

        /** Tvář viditelná kratší dobu je spíš falešný nález; její zmizení není riziko. */
        const val MIN_TRACK_MS = 300L

        /** Pásmo u okraje snímku (podíl rozměru), kde je zmizení tváře normální (odešla ze záběru). */
        const val EDGE_BAND = 0.08f

        /** Jak dlouho po zmizení se hledá nová stopa na stejném místě. */
        const val REAPPEAR_MS = 500L

        /** Největší posun středu (podíl rozměru snímku), aby šlo o tutéž tvář. */
        const val REAPPEAR_DIST = 0.15f

        /** Délka označeného úseku zmizení (od posledního jistého spatření). */
        const val VANISH_SPAN_MS = 500L

        /** Úseky stejného druhu s mezerou do této hodnoty se spojí. */
        const val MERGE_GAP_MS = 600L
    }
}
