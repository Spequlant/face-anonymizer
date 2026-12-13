package com.example.faceanonymizer

import java.io.File

/** Odkud položka historie pochází (od 2.0). */
enum class HistoryOrigin {
    /** Fotka nebo záznam z kamery – originál se nikdy neukládá, opětovný export není možný. */
    CAMERA,

    /** Soubor vybraný v galerii. */
    GALLERY,

    /** Soubor sdílený z jiné aplikace. */
    SHARE,
}

/**
 * Jedna položka historie zpracování (od 2.0). Ukládá se jen odkaz na výstup a (když k němu aplikace
 * má trvalý přístup) na zdroj – žádné náhledy ani kopie originálu.
 */
data class HistoryEntry(
    val id: Long,
    val timeMs: Long,
    val video: Boolean,
    val outputUri: String,
    /** Zdroj pro opětovný export; null = originál není k dispozici (kamera, chybějící oprávnění). */
    val sourceUri: String?,
    val origin: HistoryOrigin,
    /** [SettingsLine] použitého nastavení. */
    val settings: String,
    /** Čitelné umístění výstupu (např. Pictures/FaceAnonymizer/…). */
    val location: String,
) {
    val mime: String get() = if (video) OutputStore.MIME_MP4 else OutputStore.MIME_JPEG
    val canReExport: Boolean get() = sourceUri != null && origin != HistoryOrigin.CAMERA
}

/** Kódování historie do textu: jedna položka na řádek, pole oddělená tabulátorem. Čistě JVM. */
object HistoryCodec {
    private const val VERSION = "v1"

    fun encode(entries: List<HistoryEntry>): String = buildString {
        append(VERSION).append('\n')
        for (e in entries) {
            append(
                listOf(
                    e.id.toString(), e.timeMs.toString(), if (e.video) "V" else "P", e.outputUri,
                    e.sourceUri.orEmpty(), e.origin.name, e.settings, e.location,
                ).joinToString("\t") { escape(it) },
            ).append('\n')
        }
    }

    fun decode(text: String?): List<HistoryEntry> {
        if (text.isNullOrBlank()) return emptyList()
        val lines = text.split('\n')
        if (lines.firstOrNull()?.trim() != VERSION) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val f = line.split('\t').map { unescape(it) }
            if (f.size < 8) return@mapNotNull null
            val id = f[0].toLongOrNull() ?: return@mapNotNull null
            val time = f[1].toLongOrNull() ?: return@mapNotNull null
            if (f[3].isBlank()) return@mapNotNull null
            HistoryEntry(
                id = id,
                timeMs = time,
                video = f[2] == "V",
                outputUri = f[3],
                sourceUri = f[4].ifBlank { null },
                origin = HistoryOrigin.entries.firstOrNull { it.name == f[5] } ?: HistoryOrigin.GALLERY,
                settings = f[6],
                location = f[7],
            )
        }
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

    private fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                out.append(
                    when (s[i + 1]) {
                        't' -> '\t'
                        'n' -> '\n'
                        else -> s[i + 1]
                    },
                )
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/**
 * Historie v souboru v soukromé složce aplikace (od 2.0). Nejnovější první, nejvýš [MAX_ENTRIES].
 * Vlákna: všechny operace jsou synchronizované; soubor se zapisuje atomicky (přes dočasný soubor).
 */
class HistoryStore(private val file: File) {
    private val lock = Any()

    fun load(): List<HistoryEntry> = synchronized(lock) {
        try {
            if (file.exists()) HistoryCodec.decode(file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(entry: HistoryEntry) = update { list -> (listOf(entry) + list.filterNot { it.id == entry.id }).take(MAX_ENTRIES) }

    fun remove(id: Long) = update { list -> list.filterNot { it.id == id } }

    /** Výstup nahrazený kontrolou videa: položka se přepíše na nový soubor. */
    fun replaceOutput(oldUri: String, newUri: String, newLocation: String) = update { list ->
        list.map { if (it.outputUri == oldUri) it.copy(outputUri = newUri, location = newLocation) else it }
    }

    fun clear() = synchronized(lock) {
        file.delete()
        Unit
    }

    private fun update(change: (List<HistoryEntry>) -> List<HistoryEntry>) = synchronized(lock) {
        val next = change(load())
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(HistoryCodec.encode(next))
        if (!tmp.renameTo(file)) {
            file.writeText(HistoryCodec.encode(next))
            tmp.delete()
        }
        Unit
    }

    companion object {
        const val MAX_ENTRIES = 300
        const val FILE_NAME = "history.tsv"

        @Volatile
        private var idCounter = 0L

        /** Jedinečné id (čas v ms ×1000 + pořadí). */
        fun newId(nowMs: Long = System.currentTimeMillis()): Long = synchronized(this) {
            val candidate = nowMs * 1000
            idCounter = if (candidate > idCounter) candidate else idCounter + 1
            idCounter
        }
    }
}
