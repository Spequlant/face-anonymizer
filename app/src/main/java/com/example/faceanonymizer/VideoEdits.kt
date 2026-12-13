package com.example.faceanonymizer

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Ruční oblast přidaná v editoru videa (od 1.9). [rect] je normalizovaný (0–1) ve VZPŘÍMENÉM snímku
 * (stejné souřadnice jako zpracování). Platí od [startUs] do [endUs] a mezi tím ji sleduje [ManualRegionTracker].
 */
data class ManualRegion(
    val id: Int,
    val startUs: Long,
    val rect: FloatRect,
    val endUs: Long = Long.MAX_VALUE,
) {
    fun activeAt(tsUs: Long): Boolean = tsUs >= startUs && tsUs <= endUs
}

/**
 * Ruční odebrání (vyřazení) automaticky nalezené tváře: v čase [timeUs] uživatel klepl na tvář [rect].
 * Při zpracování se značka naváže na id stopy trackeru, která je v tu chvíli na tom místě
 * ([ExclusionBinder]); stopa pak zůstane neanonymizovaná, dokud ji tracker drží.
 */
data class ExclusionMark(val id: Int, val timeUs: Long, val rect: FloatRect)

/** Všechny ruční úpravy jednoho videa + převod na text (extra služby, uložení stavu editoru). */
data class VideoEdits(
    val added: List<ManualRegion> = emptyList(),
    val removed: List<ExclusionMark> = emptyList(),
) {
    val isEmpty: Boolean get() = added.isEmpty() && removed.isEmpty()

    fun nextId(): Int = max(added.maxOfOrNull { it.id } ?: 0, removed.maxOfOrNull { it.id } ?: 0) + 1

    fun encode(): String = buildString {
        for (a in added) {
            if (isNotEmpty()) append('|')
            append("A;").append(a.id).append(';').append(a.startUs).append(';').append(a.endUs).append(';')
            appendRect(a.rect)
        }
        for (r in removed) {
            if (isNotEmpty()) append('|')
            append("R;").append(r.id).append(';').append(r.timeUs).append(';')
            appendRect(r.rect)
        }
    }

    private fun StringBuilder.appendRect(r: FloatRect) {
        append(String.format(Locale.ROOT, "%.5f;%.5f;%.5f;%.5f", r.left, r.top, r.right, r.bottom))
    }

    companion object {
        /** Nejmenší strana ruční oblasti (normalizovaně) – menší tah je spíš omyl. */
        const val MIN_SIDE = 0.02f

        /** Rozkóduje text z [encode]; poškozené položky se přeskočí (nikdy nevyhodí výjimku). */
        fun decode(text: String?): VideoEdits {
            if (text.isNullOrBlank()) return VideoEdits()
            val added = ArrayList<ManualRegion>()
            val removed = ArrayList<ExclusionMark>()
            for (item in text.split('|')) {
                val p = item.split(';')
                try {
                    when {
                        p.size == 8 && p[0] == "A" -> {
                            val rect = rectOf(p, 4) ?: continue
                            added += ManualRegion(p[1].toInt(), p[2].toLong(), rect, p[3].toLong())
                        }
                        p.size == 7 && p[0] == "R" -> {
                            val rect = rectOf(p, 3) ?: continue
                            removed += ExclusionMark(p[1].toInt(), p[2].toLong(), rect)
                        }
                    }
                } catch (_: NumberFormatException) {
                    // Poškozená položka – přeskočit.
                }
            }
            return VideoEdits(added, removed)
        }

        private fun rectOf(p: List<String>, from: Int): FloatRect? {
            val r = normalizeRect(p[from].toFloat(), p[from + 1].toFloat(), p[from + 2].toFloat(), p[from + 3].toFloat())
            return r.takeIf { it.width >= MIN_SIDE && it.height >= MIN_SIDE }
        }

        /** Obdélník ze dvou rohů tahu prstem (libovolné pořadí), ořezaný do 0–1. */
        fun normalizeRect(x0: Float, y0: Float, x1: Float, y1: Float): FloatRect = FloatRect(
            min(x0, x1).coerceIn(0f, 1f),
            min(y0, y1).coerceIn(0f, 1f),
            max(x0, x1).coerceIn(0f, 1f),
            max(y0, y1).coerceIn(0f, 1f),
        )
    }
}

/**
 * Naváže značky „odebrat“ ([ExclusionMark]) na id stop trackeru během zpracování (čistě JVM).
 * Značka se zkouší navázat od svého času po dobu [windowUs]: vybere se stopa, jejíž box nejvíc odpovídá
 * klepnutí (střed značky uvnitř boxu nebo IoU ≥ [MIN_IOU]). Navázané id je vyřazené po zbytek videa
 * (tracker drží id i přes krátké zakrytí – znovurozpoznání z 1.7).
 *
 * Od 2.1 volitelně [followAppearance] („Sledovat vyřazené tváře“): když vyřazená tvář opustí záběr a později
 * se objeví NOVÁ stopa, která vypadá stejně, vyřadí se i ona. Protože podpis vzhledu je jen barevný histogram
 * (není to biometrie), je pravidlo záměrně přísné – nová stopa musí:
 * - vzniknout až po posledním spatření vyřazené tváře (kdo byl v záběru dřív, se nikdy nedědí),
 * - být zcela sama (vyřazená tvář teď není vidět a žádná jiná neznámá tvář se jí nepodobá),
 * - mít shodu aspoň [FOLLOW_SIMILARITY] nepřetržitě [FOLLOW_CONFIRM_FRAMES] snímků a [FOLLOW_CONFIRM_US].
 * Do potvrzení se tvář anonymizuje. Takto zděděné stopy vrací [inferredIds] (hlásí je report ke kontrole).
 */
class ExclusionBinder(
    marks: List<ExclusionMark>,
    private val windowUs: Long = DEFAULT_WINDOW_US,
    private val followAppearance: Boolean = false,
) {
    private val pending = marks.sortedBy { it.timeUs }.toMutableList()
    private val excluded = HashSet<Int>()
    private val inferred = HashSet<Int>()

    private var reference: FloatArray? = null
    private var referenceLastSeenUs = Long.MIN_VALUE
    private val firstSeenUs = HashMap<Int, Long>()
    private val streakFrames = HashMap<Int, Int>()
    private val streakStartUs = HashMap<Int, Long>()

    val excludedIds: Set<Int> get() = excluded

    /** Id vyřazená automaticky podle podobnosti (ne ručně). */
    val inferredIds: Set<Int> get() = inferred

    /** Zpracuje snímek v čase [tsUs] se stopami ([id] → normalizovaný box). */
    fun update(tsUs: Long, faces: List<FaceCandidate>) {
        for (f in faces) firstSeenUs.putIfAbsent(f.id, tsUs)
        bindMarks(tsUs, faces)
        if (followAppearance) follow(tsUs, faces)
    }

    private fun bindMarks(tsUs: Long, faces: List<FaceCandidate>) {
        if (pending.isEmpty()) return
        val it = pending.iterator()
        while (it.hasNext()) {
            val mark = it.next()
            if (tsUs < mark.timeUs) break
            if (tsUs > mark.timeUs + windowUs) {
                it.remove() // Tvář se v okně nenašla – značka propadne (raději anonymizovat).
                continue
            }
            val best = faces.filter { it.id !in excluded }.maxByOrNull { match(mark.rect, it.bounds) }
            if (best != null && match(mark.rect, best.bounds) > 0f) {
                excluded += best.id
                it.remove()
            }
        }
    }

    private fun follow(tsUs: Long, faces: List<FaceCandidate>) {
        // 1) Vzor = podpis ručně vyřazené (ne zděděné) tváře, dokud je vidět.
        val visibleMine = faces.filter { it.id in excluded && it.id !in inferred && !it.held }
        for (f in visibleMine) {
            reference = AppearanceSignature.blend(reference, f.signature, FOLLOW_KEEP)
            referenceLastSeenUs = tsUs
        }
        val ref = reference ?: return
        // Zděděné stopy vzor neobnovují, ale jejich přítomnost znamená „vyřazená osoba je v záběru“.
        if (faces.any { it.id in inferred && !it.held }) referenceLastSeenUs = tsUs

        val others = faces.filter { it.id !in excluded && !it.held && it.signature != null }
        // Nové stopy vzniklé po posledním spatření vyřazené osoby.
        val eligible = others.filter { (firstSeenUs[it.id] ?: tsUs) >= referenceLastSeenUs && referenceLastSeenUs != tsUs }
        val similar = eligible.filter { AppearanceSignature.similarity(ref, it.signature) >= FOLLOW_SIMILARITY }
        val lookAlikes = others.count { AppearanceSignature.similarity(ref, it.signature) >= FOLLOW_SIMILARITY - FOLLOW_AMBIGUITY }
        val unique = similar.size == 1 && lookAlikes == 1
        val winner = if (unique) similar.single().id else -1
        // Řady shody se drží jen u jediného vítěze; cokoli jiného řadu přeruší.
        for (id in streakFrames.keys.toList()) if (id != winner) {
            streakFrames.remove(id)
            streakStartUs.remove(id)
        }
        if (winner < 0) return
        val frames = (streakFrames[winner] ?: 0) + 1
        streakFrames[winner] = frames
        val start = streakStartUs.getOrPut(winner) { tsUs }
        if (frames >= FOLLOW_CONFIRM_FRAMES && tsUs - start >= FOLLOW_CONFIRM_US) {
            excluded += winner
            inferred += winner
            streakFrames.remove(winner)
            streakStartUs.remove(winner)
        }
    }

    fun isExcluded(id: Int): Boolean = id in excluded

    fun isInferred(id: Int): Boolean = id in inferred

    companion object {
        const val DEFAULT_WINDOW_US = 700_000L
        const val MIN_IOU = 0.2f

        /** Shoda podpisu (Bhattacharyya) pro zdědění vyřazení – záměrně vysoká. */
        const val FOLLOW_SIMILARITY = 0.93f

        /** Jiná neznámá tvář s takovou (o trochu nižší) shodou celou věc zneplatní (nejednoznačné). */
        const val FOLLOW_AMBIGUITY = 0.05f

        const val FOLLOW_CONFIRM_FRAMES = 5
        const val FOLLOW_CONFIRM_US = 300_000L

        /** Jak moc si vzor pamatuje starý vzhled (zbytek je nový snímek). */
        const val FOLLOW_KEEP = 0.9f

        /** Míra shody klepnutí a boxu stopy (0 = neshoduje se). */
        fun match(mark: FloatRect, face: FloatRect): Float {
            val iou = FaceFusion.iou(mark, face)
            val cx = (mark.left + mark.right) / 2f
            val cy = (mark.top + mark.bottom) / 2f
            val inside = cx in face.left..face.right && cy in face.top..face.bottom
            return when {
                iou >= MIN_IOU -> 1f + iou
                inside -> 0.5f + iou
                else -> 0f
            }
        }
    }
}

/**
 * Zda (a o kolik) otočit snímek z MediaMetadataRetriever, aby byl vzpřímený (čistě JVM).
 * Některé verze Androidu vrací snímek už otočený podle metadat, jiné ne: rozhodne se podle poměru stran.
 */
object FrameUpright {
    fun extraRotation(bitmapW: Int, bitmapH: Int, codedW: Int, codedH: Int, rotation: Int): Int {
        val rot = ((rotation % 360) + 360) % 360
        if (rot == 0 || bitmapW <= 0 || bitmapH <= 0 || codedW <= 0 || codedH <= 0) return 0
        if (rot == 180) return 0 // Poměr stran nic neprozradí; retriever 180° běžně aplikuje.
        val uprightLandscape = codedH > codedW // otočeno o 90/270 → strany se prohodí
        val bitmapLandscape = bitmapW > bitmapH
        if (codedW == codedH) return 0
        return if (uprightLandscape == bitmapLandscape) 0 else rot
    }
}
