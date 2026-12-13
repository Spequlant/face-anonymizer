package com.example.faceanonymizer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.faceanonymizer.databinding.ActivityShareBinding

/**
 * Cíl sdílení (od 2.0): fotky a videa poslané z jiné aplikace (ACTION_SEND / ACTION_SEND_MULTIPLE) se
 * anonymizují s uloženým nastavením aplikace a výsledek se hned nabídne ke sdílení dál (výběr aplikace).
 * Kamera se tu nespouští. Zpracování běží ve službě v popředí, takže obrazovku jde opustit.
 */
class ShareActivity : AppCompatActivity(), OfflineJob.Listener {
    private lateinit var binding: ActivityShareBinding
    private var items: List<Pair<Uri, Boolean>> = emptyList()
    private var settings = AnonymizationSettings()
    private var waitingForOurJob = false

    private val editVideo = registerForActivityResult(VideoEditActivity.Contract()) { result ->
        if (result != null) start(listOf(result.first to true), result.second)
    }

    /** Kontrola podle reportu (od 2.1). */
    private val reviewVideo = registerForActivityResult(VideoEditActivity.ReviewContract()) { result ->
        if (result != null) start(listOf(result.first to true), result.second)
    }

    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        start(items, VideoEdits())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityShareBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = SettingsStore(this).load().anonymization
        items = SharedMedia.read(this, intent)
        waitingForOurJob = savedInstanceState?.getBoolean(STATE_WAITING) ?: OfflineJob.startedFromShare
        binding.shareClose.setOnClickListener { finish() }
        binding.sharePrimary.setOnClickListener { onPrimary() }
        binding.shareSecondary.setOnClickListener {
            items.singleOrNull()?.takeIf { it.second }?.let { editVideo.launch(it.first) }
        }
        showIntro()
        OfflineJob.addListener(this)
    }

    /** Nové sdílení při otevřené obrazovce: převezme se, jen když zrovna nic neběží. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_SHORT).show()
            return
        }
        setIntent(intent)
        if (OfflineJob.state is OfflineJob.State.Done && waitingForOurJob) OfflineJob.acknowledge()
        waitingForOurJob = false
        items = SharedMedia.read(this, intent)
        showIntro()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_WAITING, waitingForOurJob)
    }

    override fun onDestroy() {
        OfflineJob.removeListener(this)
        super.onDestroy()
    }

    private fun showIntro() {
        val photos = items.count { !it.second }
        val videos = items.count { it.second }
        binding.shareSummary.text = when {
            items.isEmpty() -> getString(R.string.share_nothing)
            else -> SharedMedia.summary(this, photos, videos)
        }
        binding.shareSettings.text = SettingsSummary.describe(this, settings)
        binding.sharePrimary.isEnabled = items.isNotEmpty()
        binding.sharePrimary.setText(R.string.share_process)
        binding.shareSecondary.visibility = if (items.singleOrNull()?.second == true) View.VISIBLE else View.GONE
        binding.shareProgress.visibility = View.GONE
        binding.shareStatus.visibility = View.GONE
    }

    private fun onPrimary() {
        val state = OfflineJob.state
        if (state is OfflineJob.State.Done && waitingForOurJob) {
            startActivity(ShareResults.chooser(this, state.okResults))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            start(items, VideoEdits())
        }
    }

    private fun start(list: List<Pair<Uri, Boolean>>, edits: VideoEdits) {
        if (list.isEmpty()) return
        if (OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_LONG).show()
            return
        }
        try {
            waitingForOurJob = true
            OfflineJob.startedFromShare = true
            VideoAnonymizeService.startBatch(this, list, settings, HistoryOrigin.SHARE, edits = edits)
        } catch (e: Exception) {
            waitingForOurJob = false
            OfflineJob.startedFromShare = false
            Toast.makeText(this, getString(R.string.offline_start_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    override fun onState(state: OfflineJob.State) {
        if (isDestroyed) return
        when (state) {
            OfflineJob.State.Idle -> if (!waitingForOurJob) showIntro()
            is OfflineJob.State.Running -> {
                binding.sharePrimary.isEnabled = false
                binding.shareSecondary.visibility = View.GONE
                binding.shareProgress.visibility = View.VISIBLE
                binding.shareStatus.visibility = View.VISIBLE
                val overall = state.overall
                if (overall >= 0f && (state.progress >= 0f || state.total > 1)) {
                    if (binding.shareProgress.isIndeterminate) {
                        binding.shareProgress.visibility = View.INVISIBLE
                        binding.shareProgress.isIndeterminate = false
                        binding.shareProgress.visibility = View.VISIBLE
                    }
                    binding.shareProgress.setProgressCompat((overall * 100).toInt(), true)
                }
                val percent = if (state.progress >= 0f) getString(R.string.offline_progress, (state.progress * 100).toInt())
                else getString(R.string.offline_preparing)
                binding.shareStatus.text = if (state.total > 1) {
                    getString(R.string.batch_progress_item, state.index + 1, state.total, percent)
                } else {
                    percent
                }
                binding.shareClose.setText(R.string.share_hide)
            }
            is OfflineJob.State.Done -> if (waitingForOurJob) showDone(state)
            is OfflineJob.State.Failed -> if (waitingForOurJob) {
                showFinished(getString(R.string.offline_failed, state.message), canShare = false)
                OfflineJob.acknowledge()
                waitingForOurJob = false
            }
            OfflineJob.State.Cancelled -> if (waitingForOurJob) {
                showFinished(getString(R.string.offline_cancelled), canShare = false)
                OfflineJob.acknowledge()
                waitingForOurJob = false
            }
        }
    }

    private fun showDone(done: OfflineJob.State.Done) {
        val (ok, failed, skipped) = BatchMath.counts(done.results, maxOf(done.results.size, items.size))
        val text = buildString {
            append(getString(R.string.batch_done_summary, ok, maxOf(done.results.size, items.size), failed, skipped))
            for (r in done.results.filter { !it.ok }) append("\n• ").append(r.error ?: "?")
            done.results.mapNotNull { it.warning }.distinct().forEach { append("\n").append(getString(R.string.offline_warning_prefix, it)) }
            for (r in done.results) ReportFormat.summary(this@ShareActivity, r.report).takeIf { it.isNotEmpty() }?.let { append("\n\n").append(it) }
        }
        showFinished(text, canShare = ok > 0)
        // Jediné video s úseky k ověření: tlačítko „Zkontrolovat“ otevře editor na prvním z nich.
        val reviewable = done.results.singleOrNull { it.ok && it.report?.clean == false }
        if (reviewable != null && done.results.size == 1) {
            binding.shareSecondary.setText(R.string.offline_review)
            binding.shareSecondary.visibility = View.VISIBLE
            binding.shareSecondary.setOnClickListener { reviewVideo.launch(reviewable.source to reviewable.report!!) }
        }
        if (ok > 0) {
            // Výsledek rovnou nabídnout ke sdílení (výběr aplikace).
            binding.sharePrimary.setText(R.string.offline_share)
            binding.sharePrimary.isEnabled = true
            if (!autoShared) {
                autoShared = true
                startActivity(ShareResults.chooser(this, done.okResults))
            }
        }
    }

    private var autoShared = false

    private fun showFinished(message: String, canShare: Boolean) {
        binding.shareProgress.visibility = View.GONE
        binding.shareStatus.visibility = View.VISIBLE
        binding.shareStatus.text = message
        binding.shareSecondary.visibility = View.GONE
        binding.sharePrimary.isEnabled = canShare
        binding.shareClose.setText(R.string.share_done)
        binding.shareClose.setOnClickListener {
            if (OfflineJob.state is OfflineJob.State.Done) OfflineJob.acknowledge()
            finish()
        }
    }

    companion object {
        private const val STATE_WAITING = "waiting"
    }
}

/** Čtení sdílených souborů z intentu (od 2.0). */
object SharedMedia {
    fun read(activity: AppCompatActivity, intent: Intent?): List<Pair<Uri, Boolean>> {
        if (intent == null) return emptyList()
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        return uris.distinct().take(BatchMath.MAX_ITEMS).mapNotNull { uri ->
            val mime = runCatching { activity.contentResolver.getType(uri) }.getOrNull() ?: intent.type
            BatchMath.isVideo(mime)?.let { uri to it }
        }
    }

    fun summary(activity: AppCompatActivity, photos: Int, videos: Int): String {
        val parts = ArrayList<String>()
        if (photos > 0) parts += activity.resources.getQuantityString(R.plurals.count_photos, photos, photos)
        if (videos > 0) parts += activity.resources.getQuantityString(R.plurals.count_videos, videos, videos)
        return parts.joinToString(", ")
    }
}
