package com.example.faceanonymizer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * Popředí (foreground service, typ dataSync), ve kterém běží offline anonymizace, aby ji systém neukončil
 * po opuštění aplikace. Od 2.0 zpracuje frontu položek (videa i fotky) postupně, jednu po druhé;
 * průběh (n/N) a výsledky po položkách sdílí přes [OfflineJob] a oznámení.
 */
class VideoAnonymizeService : Service() {
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** Jedna položka fronty. */
    private class Item(val uri: Uri, val video: Boolean)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                OfflineJob.requestCancel()
                // Služba bez běžící práce (zrušení přišlo pozdě) se hned ukončí.
                if (worker?.isAlive != true) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                // Od 2.0.1 celé spuštění pod ochranou: výjimka (startForeground, čtení intentu, nastavení) nesmí
                // shodit aplikaci – uživatel dostane zprávu a podrobnosti jdou zobrazit v Nastavení → Poslední chyba.
                try {
                    // startForegroundService() vyžaduje startForeground() do několika sekund, vždy.
                    startInForeground(buildProgressNotification(-1f, null, 0, 1))
                    val items = readItems(intent)
                    if (items.isEmpty()) {
                        stopSelf()
                    } else if (worker?.isAlive != true) {
                        startWork(
                            items,
                            SettingsLine.decode(intent.getStringExtra(EXTRA_SETTINGS)),
                            intent.getBooleanExtra(EXTRA_REPLACE_SOURCE, false),
                            VideoEdits.decode(intent.getStringExtra(EXTRA_EDITS)),
                            HistoryOrigin.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ORIGIN) } ?: HistoryOrigin.GALLERY,
                        )
                    }
                } catch (e: Throwable) {
                    android.util.Log.e("FaceAnonymizer", "Spuštění zpracování selhalo.", e)
                    CrashReporter.recordCaught(this, "spuštění služby zpracování", e)
                    releaseWakeLock()
                    OfflineJob.finish(OfflineJob.State.Failed(e.message ?: e.javaClass.simpleName))
                    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun readItems(intent: Intent): List<Item> {
        val uris = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_URIS, Uri::class.java)
            ?: listOfNotNull(intent.data)
        val kinds = intent.getBooleanArrayExtra(EXTRA_KINDS)
        return uris.mapIndexed { i, uri -> Item(uri, kinds?.getOrNull(i) ?: true) }
    }

    private fun startWork(
        items: List<Item>,
        settings: AnonymizationSettings,
        replaceSource: Boolean,
        edits: VideoEdits,
        origin: HistoryOrigin,
    ) {
        val total = items.size
        val name = when {
            replaceSource -> getString(R.string.verify_job_name)
            total > 1 -> getString(R.string.batch_job_name, total)
            items[0].video -> getString(R.string.offline_job_name)
            else -> getString(R.string.photo_job_name)
        }
        OfflineJob.begin(name, total)
        acquireWakeLock()
        val thread = Thread({
            val results = ArrayList<ItemResult>()
            var cancelled = false
            var fatal: String? = null
            val trace = CrashReporter.trace(applicationContext)
            try {
                for ((index, item) in items.withIndex()) {
                    if (OfflineJob.cancelRequested.get()) {
                        cancelled = true
                        break
                    }
                    OfflineJob.progress(-1f, null, name, index, total)
                    updateNotification(buildProgressNotification(-1f, null, index, total))
                    val onProgress = { progress: Float, eta: Long? ->
                        OfflineJob.progress(progress, eta, name, index, total)
                        updateNotification(buildProgressNotification(progress, eta, index, total))
                    }
                    trace.begin(if (item.video) "video ${index + 1}/$total" else "fotka ${index + 1}/$total")
                    try {
                        val result = if (item.video) {
                            val processor = OfflineVideoProcessor(
                                applicationContext, item.uri, settings, OfflineJob.cancelRequested,
                                if (total == 1) edits else VideoEdits(), onProgress,
                            )
                            val r = processor.run()
                            val note = if (replaceSource) replaceOriginal(item.uri, r.uri, r.location) else null
                            ItemResult(
                                item.uri, true, r.uri, r.location, listOfNotNull(r.warning, note).joinToString("\n").ifEmpty { null },
                                // U kontrolního průchodu (původní soubor je nahrazen) se report nenabízí.
                                report = if (replaceSource) null else r.report,
                            )
                        } else {
                            trace.stage("fotka: zpracování")
                            val r = GalleryPhotoProcessor(applicationContext, item.uri, settings, { OfflineJob.cancelRequested.get() }) { p ->
                                onProgress(p, null)
                            }.run()
                            ItemResult(item.uri, false, r.uri, r.location, r.warning)
                        }
                        results += result
                        if (item.video) runCatching { CrashReporter.onJobSucceeded(applicationContext) }
                        trace.stage("zápis do historie")
                        if (!replaceSource) recordHistory(item, result, settings, origin)
                        trace.end(true)
                    } catch (e: OfflineVideoProcessor.CancelledException) {
                        trace.end(true)
                        cancelled = true
                        break
                    } catch (e: GalleryPhotoProcessor.Cancelled) {
                        trace.end(true)
                        cancelled = true
                        break
                    } catch (e: Throwable) {
                        trace.end(false)
                        val message = e.message ?: getString(R.string.offline_failed_generic)
                        android.util.Log.e("FaceAnonymizer", "Položka ${index + 1}/$total selhala.", e)
                        CrashReporter.recordCaught(applicationContext, "položka ${index + 1}/$total", e)
                        results += ItemResult(item.uri, item.video, null, "", error = message)
                        if (total == 1) fatal = message
                    }
                }
            } catch (e: Throwable) {
                // Chyba mimo zpracování položky (oznámení, průběh…): dávka se ukončí s hlášením, ne pádem.
                trace.end(false)
                android.util.Log.e("FaceAnonymizer", "Fronta zpracování selhala.", e)
                CrashReporter.recordCaught(applicationContext, "fronta zpracování", e)
                if (total == 1 || results.isEmpty()) fatal = e.message ?: e.javaClass.simpleName
            }
            val finalState = when {
                total == 1 && fatal != null -> OfflineJob.State.Failed(fatal)
                results.isEmpty() && fatal != null -> OfflineJob.State.Failed(fatal)
                results.isEmpty() && cancelled -> OfflineJob.State.Cancelled
                else -> OfflineJob.State.Done(results, cancelled, total)
            }
            runCatching { releaseWakeLock() }
            OfflineJob.finish(finalState)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            runCatching { postResultNotification(finalState, total) }
            stopSelf()
        }, "OfflineVideo")
        worker = thread
        thread.start()
    }

    private fun recordHistory(item: Item, result: ItemResult, settings: AnonymizationSettings, origin: HistoryOrigin) {
        val out = result.uri ?: return
        try {
            AppHistory.record(
                this, video = item.video, output = out, location = result.location,
                source = item.uri.takeIf { AppHistory.hasPersistedAccess(this, it) }, origin = origin, settings = settings,
            )
        } catch (e: Exception) {
            android.util.Log.w("FaceAnonymizer", "Záznam do historie selhal.", e)
        }
    }

    /** Smaže původní nahraný záznam (patří aplikaci). Vrací poznámku pro uživatele. */
    private fun replaceOriginal(uri: Uri, newUri: Uri?, newLocation: String): String =
        try {
            val deleted = if (uri.scheme == "file") {
                uri.path?.let { java.io.File(it).delete() } ?: false
            } else {
                contentResolver.delete(uri, null, null) > 0
            }
            if (newUri != null) runCatching { AppHistory.replaceOutput(this, uri, newUri, newLocation) }
            getString(if (deleted) R.string.verify_original_replaced else R.string.verify_original_kept)
        } catch (e: Exception) {
            android.util.Log.w("FaceAnonymizer", "Původní záznam nejde smazat.", e)
            getString(R.string.verify_original_kept)
        }

    override fun onDestroy() {
        // Systém službu ukončil (nebo skončila): pokud ještě běží práce, zrušíme ji.
        if (worker?.isAlive == true) OfflineJob.requestCancel()
        releaseWakeLock()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notifikace

    private fun startInForeground(notification: Notification) {
        ensureChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun buildProgressNotification(progress: Float, etaSeconds: Long?, index: Int, total: Int): Notification {
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, VideoAnonymizeService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, if (OfflineJob.startedFromShare) ShareActivity::class.java else MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val itemText = if (progress >= 0f) {
            val percent = (progress * 100).toInt()
            if (etaSeconds != null) {
                getString(R.string.offline_progress_eta, percent, formatEta(etaSeconds))
            } else {
                getString(R.string.offline_progress, percent)
            }
        } else {
            getString(R.string.offline_preparing)
        }
        val text = if (total > 1) getString(R.string.batch_progress_item, index + 1, total, itemText) else itemText
        val overall = BatchMath.overall(index, total, progress)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_anon)
            .setContentTitle(getString(R.string.offline_notification_title))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.offline_cancel), cancelIntent)
        if (overall >= 0f && (progress >= 0f || total > 1)) {
            builder.setProgress(100, (overall * 100).toInt(), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun updateNotification(notification: Notification) {
        if (!canNotify()) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Oprávnění uživatel odebral za běhu; zpracování pokračuje bez aktualizace.
        }
    }

    private fun postResultNotification(state: OfflineJob.State, total: Int) {
        if (!canNotify()) return
        val text = when (state) {
            is OfflineJob.State.Done -> if (total > 1 || state.cancelled) {
                val (ok, failed, skipped) = BatchMath.counts(state.results, total)
                getString(R.string.batch_done_summary, ok, total, failed, skipped)
            } else {
                getString(R.string.offline_done_notification, state.location)
            }
            is OfflineJob.State.Failed -> state.message
            OfflineJob.State.Cancelled -> getString(R.string.offline_cancelled)
            else -> return
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_anon)
            .setContentTitle(getString(R.string.offline_notification_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        val done = (state as? OfflineJob.State.Done)?.okResults.orEmpty()
        val single = done.singleOrNull()
        val pending = if (single != null && total == 1) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(single.uri, single.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            PendingIntent.getActivity(this, 2, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } else {
            PendingIntent.getActivity(
                this, 0, Intent(this, HistoryActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        builder.setContentIntent(pending)
        if (done.isNotEmpty()) {
            val share = ShareResults.chooser(this, done)
            builder.addAction(
                0, getString(R.string.offline_share),
                PendingIntent.getActivity(this, 3, share, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        try {
            NotificationManagerCompat.from(this).notify(RESULT_NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
            // Bez oprávnění k notifikacím výsledek uvidí uživatel v aplikaci.
        }
    }

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.offline_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    // ------------------------------------------------------------------ wake lock

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FaceAnonymizer:offline").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.example.faceanonymizer.action.START_OFFLINE"
        const val ACTION_CANCEL = "com.example.faceanonymizer.action.CANCEL_OFFLINE"
        private const val CHANNEL_ID = "offline_processing"
        private const val NOTIFICATION_ID = 42
        private const val RESULT_NOTIFICATION_ID = 43
        private const val WAKE_LOCK_TIMEOUT_MS = 4L * 60 * 60 * 1000
        private const val EXTRA_SETTINGS = "settings"
        private const val EXTRA_URIS = "uris"
        private const val EXTRA_KINDS = "kinds"
        private const val EXTRA_ORIGIN = "origin"
        private const val EXTRA_REPLACE_SOURCE = "replaceSource"
        private const val EXTRA_EDITS = "edits"

        /**
         * Spustí zpracování jednoho videa; [uri] musí být čitelné (oprávnění se předá přes FLAG_GRANT_READ_URI_PERMISSION).
         * [replaceSource] = true (od 1.8): kontrolní průchod právě nahraného videa – po úspěchu se původní
         * záznam (soubor aplikace) smaže, aby nezůstala verze s případně přehlédnutou tváří. Po zrušení
         * nebo chybě zůstane původní záznam beze změny.
         */
        fun start(
            context: Context,
            uri: Uri,
            settings: AnonymizationSettings,
            replaceSource: Boolean = false,
            edits: VideoEdits = VideoEdits(),
            origin: HistoryOrigin = HistoryOrigin.GALLERY,
        ) = startBatch(context, listOf(uri to true), settings, origin, replaceSource, edits)

        /** Dávka (od 2.0): [items] = URI + true pro video / false pro fotku; zpracují se postupně. */
        fun startBatch(
            context: Context,
            items: List<Pair<Uri, Boolean>>,
            settings: AnonymizationSettings,
            origin: HistoryOrigin,
            replaceSource: Boolean = false,
            edits: VideoEdits = VideoEdits(),
        ) {
            require(items.isNotEmpty())
            val uris = ArrayList(items.map { it.first })
            val intent = Intent(context, VideoAnonymizeService::class.java)
                .setAction(ACTION_START)
                .setData(uris[0])
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putParcelableArrayListExtra(EXTRA_URIS, uris)
                .putExtra(EXTRA_KINDS, items.map { it.second }.toBooleanArray())
                .putExtra(EXTRA_SETTINGS, SettingsLine.encode(settings))
                .putExtra(EXTRA_ORIGIN, origin.name)
                .putExtra(EXTRA_REPLACE_SOURCE, replaceSource)
                .putExtra(EXTRA_EDITS, edits.encode())
            // ClipData přenese čtecí oprávnění na všechny URI (sdílení z jiné aplikace).
            val clip = ClipData.newRawUri("", uris[0])
            for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
            intent.clipData = clip
            ContextCompat.startForegroundService(context, intent)
        }

        fun formatEta(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            return if (s >= 3600) {
                "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60)
            } else {
                "%d:%02d".format(s / 60, s % 60)
            }
        }
    }
}

/** Sdílení výsledků (od 2.0): jeden soubor = ACTION_SEND, více = ACTION_SEND_MULTIPLE; vždy přes výběr aplikace. */
object ShareResults {
    fun intent(results: List<ItemResult>): Intent {
        val uris = ArrayList(results.mapNotNull { it.uri })
        val mime = ShareMime.common(results.map { it.mime })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        val clip = ClipData.newRawUri("", uris[0])
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        send.clipData = clip
        return send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun chooser(context: Context, results: List<ItemResult>): Intent =
        Intent.createChooser(intent(results), context.getString(R.string.share_results_chooser))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Společný MIME pro sdílení více souborů (čistě JVM, testované). */
object ShareMime {
    fun common(mimes: List<String>): String {
        val distinct = mimes.distinct()
        if (distinct.size == 1) return distinct[0]
        val tops = distinct.map { it.substringBefore('/') }.distinct()
        return if (tops.size == 1) tops[0] + "/*" else "*/*"
    }
}
