package com.example.faceanonymizer

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Čistě JVM část hlášení chyb (od 2.0.1): skládání textu se stacktrace a vytahování čitelných řetězců
 * z tombstonu. Nic z Androidu, takže jde otestovat jednotkovými testy.
 */
object CrashText {
    const val MAX_STACK_CHARS = 14_000

    /** Přečte nejvýš [cap] bajtů (InputStream.readNBytes je až od API 33). */
    fun readCapped(input: java.io.InputStream, cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < cap) {
            val n = input.read(buf, 0, minOf(buf.size, cap - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun stack(t: Throwable): String {
        val text = try {
            t.stackTraceToString()
        } catch (_: Throwable) {
            t.toString()
        }
        return if (text.length <= MAX_STACK_CHARS) text else text.take(MAX_STACK_CHARS) + "\n… (zkráceno)"
    }

    fun build(kind: String, header: List<Pair<String, String>>, thread: String?, t: Throwable): String = buildString {
        append("== ").append(kind).append(" ==\n")
        for ((k, v) in header) append(k).append(": ").append(v).append('\n')
        if (thread != null) append("Vlákno: ").append(thread).append('\n')
        append('\n').append(stack(t)).append('\n')
    }

    /**
     * Čitelné ASCII řetězce (≥ [min] znaků) z binárních dat – z tombstonu (protobuf) tak zbudou názvy knihoven,
     * funkcí a hláška o signálu. Zajímavé řádky (.so, signál, abort, naše třídy) jdou první; max [limit] řádků.
     */
    fun printableStrings(bytes: ByteArray, min: Int = 6, limit: Int = 80): List<String> {
        val all = LinkedHashSet<String>()
        val cur = StringBuilder()
        fun flush() {
            if (cur.length >= min) all += cur.toString().take(200)
            cur.setLength(0)
        }
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126) cur.append(c.toChar()) else flush()
        }
        flush()
        fun interesting(s: String) = s.contains(".so") || s.contains("SIG", ignoreCase = false) ||
            s.contains("abort", ignoreCase = true) || s.contains("faceanonymizer") || s.contains("mediapipe", ignoreCase = true) ||
            s.contains("tflite", ignoreCase = true) || s.contains("Fatal", ignoreCase = true)
        val (first, rest) = all.partition { interesting(it) }
        return (first + rest).take(limit)
    }
}

/**
 * Stopa zpracování v souboru (od 2.0.1): do souboru se po krocích zapisuje, co se právě dělá. Když proces
 * zemře nativním pádem nebo je zabit systémem, výjimkový handler nic nezachytí – podle poslední stopy ale
 * při dalším spuštění poznáme, ve kterém kroku to bylo. Čistě JVM (soubor + číslo procesu).
 */
class PipelineTrace(private val file: File, private val pid: Int, private val clock: () -> Long = System::currentTimeMillis) {
    private var what = ""

    class Entry(val running: Boolean, val pid: Int, val timeMs: Long, val what: String, val stage: String)

    fun begin(what: String) {
        this.what = what
        write(true, "start")
    }

    fun stage(stage: String) = write(true, stage)

    fun end(ok: Boolean) = write(false, if (ok) "ok" else "error")

    @Synchronized
    private fun write(running: Boolean, stage: String) {
        try {
            val line = listOf(if (running) "RUNNING" else "DONE", pid, clock(), what.replace('|', '/'), stage.replace('|', '/'))
                .joinToString("|")
            file.parentFile?.mkdirs()
            file.writeText(line)
        } catch (_: Throwable) {
            // Diagnostika nesmí shodit zpracování.
        }
    }

    fun read(): Entry? = parse(runCatching { file.readText() }.getOrNull())

    /** Nedokončené zpracování z JINÉHO procesu (= proces zemřel uprostřed práce), jinak null. */
    fun unfinishedFromOtherProcess(): Entry? = read()?.takeIf { it.running && it.pid != pid }

    fun clear() {
        runCatching { file.delete() }
    }

    companion object {
        fun parse(text: String?): Entry? {
            val p = text?.trim()?.split('|') ?: return null
            if (p.size < 5) return null
            return Entry(
                running = p[0] == "RUNNING",
                pid = p[1].toIntOrNull() ?: return null,
                timeMs = p[2].toLongOrNull() ?: return null,
                what = p[3],
                stage = p.subList(4, p.size).joinToString("|"),
            )
        }
    }
}

/**
 * Pojistka proti nativnímu pádu modelu SPZ (od 2.0.1). Před prvním načtením modelu se založí soubor
 * „pending“, po prvním úspěšném běhu se smaže. Najde-li ho aplikace při startu z jiného procesu, znamená to,
 * že proces zemřel při načítání nebo prvním použití modelu → model se vypne a použije se heuristika z 1.9.
 * Čistě JVM (soubory + číslo procesu).
 */
class PlateGuard(private val dir: File, private val pid: Int, private val name: String = "plate_model") {
    private val pending = File(dir, "$name.pending")
    private val disabled = File(dir, "$name.disabled")

    fun isDisabled(): Boolean = disabled.exists()

    fun disabledSinceMs(): Long? = disabled.takeIf { it.exists() }?.lastModified()

    /** Při startu aplikace: vrací true, pokud se model právě vypnul kvůli nedokončenému načtení. */
    fun onStartup(): Boolean {
        if (!pending.exists()) return false
        val oldPid = runCatching { pending.readText().trim().toInt() }.getOrNull()
        if (oldPid == pid) return false
        runCatching {
            dir.mkdirs()
            disabled.writeText("Proces $oldPid zemřel při načítání nebo prvním použití: $name.")
            pending.delete()
        }
        return true
    }

    fun markPending() {
        runCatching {
            if (!pending.exists()) {
                dir.mkdirs()
                pending.writeText(pid.toString())
            }
        }
    }

    fun markVerified() {
        if (pending.exists()) runCatching { pending.delete() }
    }

    fun reset() {
        runCatching { pending.delete() }
        runCatching { disabled.delete() }
    }
}

/** Android část: soubory v soukromé složce, hlavička s verzí a zařízením, handler nezachycených výjimek. */
object CrashReporter {
    const val FATAL_FILE = "last_crash.txt"
    const val ERROR_FILE = "last_error.txt"
    private const val TRACE_FILE = "pipeline_trace.txt"
    private const val THUMB_TRACE_FILE = "thumb_trace.txt"
    private const val SAFE_MODE_FILE = "safe_mode.txt"
    private const val GPU_GUARD = "gpu_landmarker"
    private const val PREFS = "crash_reporter"
    private const val KEY_SEEN = "seen_ms"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var traceInstance: PipelineTrace? = null

    /** Jedna sdílená stopa na proces (název úlohy si pamatuje objekt), soubor v soukromé složce. */
    fun trace(context: Context): PipelineTrace = traceInstance ?: synchronized(this) {
        traceInstance ?: PipelineTrace(File(context.applicationContext.filesDir, TRACE_FILE), Process.myPid())
            .also { traceInstance = it }
    }

    fun plateGuard(context: Context): PlateGuard =
        PlateGuard(context.applicationContext.filesDir, Process.myPid())

    /** Pojistka GPU delegáta živého landmarkeru: pending při vytvoření, ověřeno prvním výsledkem. */
    fun gpuGuard(context: Context): PlateGuard =
        PlateGuard(context.applicationContext.filesDir, Process.myPid(), GPU_GUARD)

    fun safeMode(context: Context): SafeMode = SafeMode(File(context.applicationContext.filesDir, SAFE_MODE_FILE))

    /** Samostatná stopa miniatury (běží mimo vlákno zpracování, nesmí přepisovat jeho stopu). */
    private var thumbTraceInstance: PipelineTrace? = null

    fun thumbTrace(context: Context): PipelineTrace = thumbTraceInstance ?: synchronized(this) {
        thumbTraceInstance ?: PipelineTrace(File(context.applicationContext.filesDir, THUMB_TRACE_FILE), Process.myPid())
            .also { thumbTraceInstance = it }
    }

    /** Smí se použít GPU delegát živého landmarkeru? (Ne po pádu při jeho načtení ani po smrti procesu při zpracování videa.) */
    fun gpuAllowed(context: Context): Boolean = !gpuGuard(context).isDisabled() && !safeMode(context).gpuOff()

    /** Úspěšně dokončené zpracování videa: vynuluje počítadla úmrtí. */
    fun onJobSucceeded(context: Context) {
        safeMode(context).onJobSucceeded()
    }

    /** Tlačítko „Znovu povolit“: model SPZ, GPU i hardwarové kodeky. */
    fun resetSafeguards(context: Context) {
        plateGuard(context).reset()
        gpuGuard(context).reset()
        safeMode(context).reset()
    }

    fun anySafeguardActive(context: Context): Boolean =
        plateGuard(context).isDisabled() || gpuGuard(context).isDisabled() || safeMode(context).isActive()

    /** Zavolá se jednou z [FaceAnonymizerApp]; výjimka se zapíše do souboru a pak se předá systému. */
    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app
        plateGuard(app).onStartup()
        gpuGuard(app).onStartup()
        // Proces z minula zemřel uprostřed zpracování videa → započítat (GPU vypnout, po 2× v kodeku software).
        runCatching { trace(app).unfinishedFromOtherProcess()?.let { safeMode(app).registerDeath(it) } }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = trace(app).read()
                val text = CrashText.build("PÁD APLIKACE", header(app), thread.name, error) +
                    (trace?.let { "\nStopa zpracování: ${describe(it)}\n" } ?: "")
                File(app.filesDir, FATAL_FILE).writeText(text)
            } catch (_: Throwable) {
                // Hlášení nesmí samo způsobit další pád.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Zachycená (ošetřená) chyba – nepadá, jen se zapíše, aby šla zobrazit v Nastavení → Poslední chyba. */
    fun recordCaught(context: Context?, where: String, error: Throwable) {
        val app = (context?.applicationContext ?: appContext) ?: return
        try {
            val text = CrashText.build("OŠETŘENÁ CHYBA: $where", header(app), Thread.currentThread().name, error)
            File(app.filesDir, ERROR_FILE).writeText(text)
        } catch (_: Throwable) {
        }
    }

    fun header(context: Context): List<Pair<String, String>> {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClass = am?.memoryClass
        val info = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        return listOf(
            "Aplikace" to "${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})",
            "Čas" to time,
            "Zařízení" to "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
            "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "ABI" to Build.SUPPORTED_ABIS.joinToString(),
            "Paměť" to "limit haldy ${memoryClass ?: "?"} MB, volná RAM ${info.availMem / (1024 * 1024)} MB z ${info.totalMem / (1024 * 1024)} MB",
        )
    }

    fun describe(e: PipelineTrace.Entry): String {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(e.timeMs))
        return "${e.what} – ${e.stage} (${time}, ${if (e.running) "NEDOKONČENO" else "dokončeno"})"
    }

    private fun read(context: Context, name: String): String? =
        File(context.filesDir, name).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    /** Důvody posledních ukončení procesu (Android 11+): u nativního pádu i čitelné řetězce z tombstonu. */
    fun exitReasons(context: Context, max: Int = 5): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ""
        val infos = try {
            am.getHistoricalProcessExitReasons(context.packageName, 0, max)
        } catch (_: Throwable) {
            return ""
        }
        if (infos.isEmpty()) return ""
        return buildString {
            for (i in infos) {
                append("• ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(i.timestamp)))
                append("  ").append(reasonName(i.reason))
                append(", stav ").append(i.status)
                append(", důležitost ").append(i.importance)
                append(", RSS ").append(i.rss / 1024).append(" MB\n")
                i.description?.takeIf { it.isNotBlank() }?.let { append("  ").append(it).append('\n') }
                if (i.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    val bytes = try {
                        i.traceInputStream?.use { CrashText.readCapped(it, 2 * 1024 * 1024) }
                    } catch (_: Throwable) {
                        null
                    }
                    val parsed = bytes?.let { TombstoneParser.parse(it) }
                    if (parsed != null) {
                        append("  Tombstone (backtrace padlého vlákna):\n")
                        append(TombstoneParser.render(parsed))
                    } else if (bytes != null) {
                        val strings = CrashText.printableStrings(bytes, limit = 40)
                        if (strings.isNotEmpty()) {
                            append("  Tombstone (protobuf se nepodařilo přečíst, výběr řetězců):\n")
                            for (s in strings) append("    ").append(s).append('\n')
                        }
                    }
                }
            }
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH (výjimka)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (nativní pád)"
        ApplicationExitInfo.REASON_ANR -> "ANR (neodpovídá)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (málo paměti)"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (zabito signálem)"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "reason=$reason"
    }

    /** Celá zpráva pro obrazovku „Poslední chyba“ (a ke zkopírování / sdílení). */
    fun fullReport(context: Context): String = buildString {
        val fatal = read(context, FATAL_FILE)
        val caught = read(context, ERROR_FILE)
        val unfinished = trace(context).unfinishedFromOtherProcess()
        val lastTrace = trace(context).read()
        val guard = plateGuard(context)
        val exits = exitReasons(context)
        val thumb = CrashReporter.thumbTrace(context).read()
        val safe = safeMode(context).state()
        if (fatal == null && caught == null && unfinished == null && lastTrace == null && !anySafeguardActive(context) && exits.isEmpty() && thumb == null) return ""
        for ((k, v) in header(context)) append(k).append(": ").append(v).append('\n')
        append('\n')
        if (unfinished != null) {
            append("== NEDOKONČENÉ ZPRACOVÁNÍ ==\nProces zemřel uprostřed práce (nativní pád, nedostatek paměti nebo zabití systémem).\n")
            append("Poslední krok: ").append(describe(unfinished)).append("\n\n")
        } else if (lastTrace != null) {
            append("Poslední zpracování: ").append(describe(lastTrace)).append("\n\n")
        }
        if (thumb != null && thumb.running) {
            append("Miniatura videa: ").append(describe(thumb)).append("\n\n")
        }
        if (guard.isDisabled()) {
            append("Model SPZ je VYPNUTÝ (aplikace při jeho načtení spadla; používá se heuristika z 1.9).\n\n")
        }
        if (gpuGuard(context).isDisabled() || safe.gpuOff) {
            append("GPU delegát živého náhledu je VYPNUTÝ (proces zemřel při zpracování videa nebo při načtení GPU; živý náhled běží na CPU).\n\n")
        }
        if (safe.codecDeaths >= SafeMode.SW_AFTER) {
            append("Hardwarové kodeky jsou VYPNUTÉ (proces ${safe.codecDeaths}× po sobě zemřel v kroku kodeku; používá se software c2.android.*).\n\n")
        } else if (safe.codecDeaths > 0) {
            append("Počet po sobě jdoucích úmrtí v kroku kodeku: ${safe.codecDeaths} (od ${SafeMode.SW_AFTER} se přepne na software).\n\n")
        }
        if (fatal != null) append(fatal).append('\n')
        if (caught != null) append(caught).append('\n')
        if (exits.isNotEmpty()) append("== DŮVODY POSLEDNÍCH UKONČENÍ PROCESU ==\n").append(exits)
    }

    fun clear(context: Context) {
        File(context.filesDir, FATAL_FILE).delete()
        File(context.filesDir, ERROR_FILE).delete()
        trace(context).clear()
        thumbTrace(context).clear()
    }

    /**
     * Čas nejnovější nepřečtené události (pád, nedokončené zpracování, vypnutí modelu, kritické ukončení
     * procesu), nebo null, když není nic nového. Používá se k jednorázové nabídce „Zobrazit podrobnosti“.
     */
    fun unseenEventMs(context: Context): Long? {
        val seen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SEEN, 0L)
        val times = ArrayList<Long>()
        File(context.filesDir, FATAL_FILE).takeIf { it.exists() }?.let { times += it.lastModified() }
        trace(context).unfinishedFromOtherProcess()?.let { times += it.timeMs }
        plateGuard(context).disabledSinceMs()?.let { times += it }
        gpuGuard(context).disabledSinceMs()?.let { times += it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            runCatching {
                am?.getHistoricalProcessExitReasons(context.packageName, 0, 5)?.forEach { i ->
                    val critical = i.reason == ApplicationExitInfo.REASON_CRASH || i.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        i.reason == ApplicationExitInfo.REASON_ANR ||
                        (i.reason == ApplicationExitInfo.REASON_LOW_MEMORY && i.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
                    if (critical) times += i.timestamp
                }
            }
        }
        return times.maxOrNull()?.takeIf { it > seen }
    }

    fun markSeen(context: Context, timeMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SEEN, timeMs).apply()
    }
}
