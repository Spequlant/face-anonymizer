package com.example.faceanonymizer

import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Výsledek jedné položky dávky (od 2.0). */
data class ItemResult(
    val source: Uri,
    val video: Boolean,
    /** Výstup v galerii, nebo null (chyba / zrušeno). */
    val uri: Uri?,
    val location: String,
    val warning: String? = null,
    /** Chybová zpráva; null = úspěch. */
    val error: String? = null,
    /** Report jistoty detekce u videa (od 2.1), nebo null. */
    val report: ProcessingReport? = null,
) {
    val ok: Boolean get() = error == null && uri != null
    val mime: String get() = if (video) OutputStore.MIME_MP4 else OutputStore.MIME_JPEG
}

/**
 * Sdílený stav offline zpracování (video, od 2.0 i fotky a dávky) mezi službou [VideoAnonymizeService]
 * a obrazovkami ([MainActivity], [ShareActivity]). Změny se oznamují vždy na hlavním vlákně.
 */
object OfflineJob {
    sealed class State {
        data object Idle : State()

        /**
         * [progress] 0..1 aktuální položky, nebo záporné, když není známa délka videa.
         * [index] pořadí položky od 0, [total] počet položek v dávce.
         */
        data class Running(
            val progress: Float,
            val etaSeconds: Long?,
            val name: String,
            val index: Int = 0,
            val total: Int = 1,
        ) : State() {
            /** Průběh celé dávky 0..1 (nebo záporný). */
            val overall: Float get() = BatchMath.overall(index, total, progress)
        }

        /** Dávka skončila (i částečně): výsledky po položkách; [cancelled] = zbytek zrušen uživatelem. */
        data class Done(
            val results: List<ItemResult>,
            val cancelled: Boolean = false,
            val total: Int = results.size,
        ) : State() {
            /** Jediná položka (dosavadní chování pro jedno video). */
            val single: ItemResult? get() = results.singleOrNull()
            val uri: Uri? get() = single?.uri
            val location: String get() = single?.location.orEmpty()
            val warning: String? get() = single?.warning
            val okResults: List<ItemResult> get() = results.filter { it.ok }
        }

        data class Failed(val message: String) : State()
        data object Cancelled : State()
    }

    fun interface Listener {
        fun onState(state: State)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val cancelFlag = AtomicBoolean(false)

    @Volatile
    var state: State = State.Idle
        private set

    /** Kdo dávku spustil: true = obrazovka sdílení (výsledek se nabídne ke sdílení tam, ne v hlavní aktivitě). */
    @Volatile
    var startedFromShare: Boolean = false

    val isRunning: Boolean get() = state is State.Running

    val cancelRequested: AtomicBoolean get() = cancelFlag

    fun addListener(listener: Listener) {
        listeners += listener
        listener.onState(state)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun requestCancel() {
        cancelFlag.set(true)
    }

    fun begin(name: String, total: Int = 1) {
        cancelFlag.set(false)
        publish(State.Running(-1f, null, name, 0, total))
    }

    fun progress(progress: Float, etaSeconds: Long?, name: String, index: Int = 0, total: Int = 1) {
        publish(State.Running(progress, etaSeconds, name, index, total))
    }

    fun finish(state: State) {
        publish(state)
    }

    /** Po zobrazení výsledku se stav vrátí do klidu. */
    fun acknowledge() {
        if (state !is State.Running) {
            startedFromShare = false
            publish(State.Idle)
        }
    }

    private fun publish(newState: State) {
        state = newState
        handler.post {
            // Od 2.0.1: výjimka v jednom posluchači (obrazovce) nesmí shodit aplikaci ani ostatní posluchače.
            listeners.forEach { l ->
                try {
                    l.onState(newState)
                } catch (e: Exception) {
                    android.util.Log.e("FaceAnonymizer", "Posluchač stavu zpracování selhal.", e)
                    CrashReporter.recordCaught(null, "zobrazení stavu zpracování", e)
                }
            }
        }
    }
}

/** Výpočty pro dávku (čistě JVM, testované). */
object BatchMath {
    const val MAX_ITEMS = 30

    fun overall(index: Int, total: Int, itemProgress: Float): Float {
        if (total <= 1) return itemProgress
        val p = if (itemProgress < 0f) 0f else itemProgress.coerceIn(0f, 1f)
        return ((index.coerceIn(0, total) + p) / total).coerceIn(0f, 1f)
    }

    /** Typ položky podle MIME (null = nepodporovaný). */
    fun isVideo(mime: String?): Boolean? = when {
        mime == null -> null
        mime.startsWith("video/") -> true
        mime.startsWith("image/") -> false
        else -> null
    }

    /** Souhrn dávky: (úspěšné, chyby, nezpracované). */
    fun counts(results: List<ItemResult>, total: Int): Triple<Int, Int, Int> = countsOf(results.map { it.ok }, total)

    /** Totéž nad příznaky úspěchu (bez Android Uri, pro testy). */
    fun countsOf(ok: List<Boolean>, total: Int): Triple<Int, Int, Int> {
        val good = ok.count { it }
        return Triple(good, ok.size - good, (total - ok.size).coerceAtLeast(0))
    }
}
