package com.example.faceanonymizer

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File

/** Android přístup k [HistoryStore] (od 2.0): soubor v soukromé složce aplikace, oprávnění ke zdrojům. */
object AppHistory {
    fun store(context: Context): HistoryStore = HistoryStore(File(context.filesDir, HistoryStore.FILE_NAME))

    fun record(
        context: Context,
        video: Boolean,
        output: Uri,
        location: String,
        source: Uri?,
        origin: HistoryOrigin,
        settings: AnonymizationSettings,
    ) {
        store(context).add(
            HistoryEntry(
                id = HistoryStore.newId(),
                timeMs = System.currentTimeMillis(),
                video = video,
                outputUri = output.toString(),
                sourceUri = source?.toString(),
                origin = origin,
                // Bez cesty k obrázku masky (cesta do soukromých souborů nic neříká a může zmizet).
                settings = SettingsLine.encode(settings.copy(maskImagePath = null)),
                location = location,
            ),
        )
    }

    fun replaceOutput(context: Context, old: Uri, new: Uri, location: String) =
        store(context).replaceOutput(old.toString(), new.toString(), location)

    /**
     * Zkusí si podržet trvalý přístup ke zdroji (výběr fotek / dokumentů to umí; sdílení z jiné aplikace
     * většinou ne). Bez něj se zdroj do historie neukládá a opětovný export není možný.
     */
    fun tryPersist(context: Context, uri: Uri): Boolean =
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: Exception) {
            false
        }

    fun hasPersistedAccess(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    /** Uvolní trvalý přístup ke zdroji (smazání položky / vymazání historie). */
    fun release(context: Context, uri: String?) {
        if (uri == null) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Zdroj je pořád čitelný (oprávnění trvá a soubor existuje). */
    fun sourceReadable(context: Context, uri: String?): Boolean {
        if (uri == null) return false
        return try {
            context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
