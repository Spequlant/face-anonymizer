package com.example.faceanonymizer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import com.example.faceanonymizer.databinding.ActivityVideoEditBinding
import com.google.android.material.chip.Chip
import com.google.android.material.slider.Slider
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Ruční doladění videa z galerie před offline zpracováním (od 1.9).
 *
 * Uživatel posuvníkem vybere okamžik, tahem přidá obdélník (od toho okamžiku se sleduje automaticky,
 * [ManualRegionTracker]) nebo v režimu „Odebrat“ klepne na nalezenou tvář (ta se pak neanonymizuje,
 * [ExclusionBinder]). „Zpracovat“ vrátí úpravy volajícímu ([Contract]); stav editoru přežije otočení
 * obrazovky (onSaveInstanceState). Video se nikam neukládá – čte se jen pro náhled.
 */
class VideoEditActivity : AppCompatActivity() {
    private lateinit var binding: ActivityVideoEditBinding
    private lateinit var uri: Uri
    private var edits = VideoEdits()
    private var durationMs = 0L
    private var currentUs = 0L
    private var codedW = 0
    private var codedH = 0
    private var rotation = 0

    /** Časy (ms) úseků z reportu ke kontrole (od 2.1); prázdné, když editor není otevřen z reportu. */
    private var reviewMs = LongArray(0)

    /** Tváře nalezené na zobrazeném snímku (normalizovaně) a čas snímku, ke kterému patří. */
    private var faces: List<FloatRect> = emptyList()
    /** Landmarky týchž tváří (pro náhled „před/po“, od 2.0). */
    private var faceLandmarks: List<List<NormPoint>> = emptyList()
    private var facesAtUs = -1L
    private var frameBitmap: Bitmap? = null
    private var requestSeq = 0

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private var retriever: MediaMetadataRetriever? = null
    private var verifier: FrameVerifier? = null
    private var verifierTried = false
    private val main = Handler(Looper.getMainLooper())
    private val seekRunnable = Runnable { loadFrame(currentUs, exact = false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVideoEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        uri = intent.data ?: run {
            finish()
            return
        }
        if (savedInstanceState != null) {
            edits = VideoEdits.decode(savedInstanceState.getString(STATE_EDITS))
            currentUs = savedInstanceState.getLong(STATE_TIME, 0L)
        }
        reviewMs = intent.getLongArrayExtra(EXTRA_REVIEW_MS) ?: LongArray(0)
        if (savedInstanceState == null) {
            val start = intent.getLongExtra(EXTRA_START_MS, -1L)
            if (start >= 0L) currentUs = max(0L, start - REVIEW_LEAD_MS) * 1000L
        }
        setupControls()
        refreshList()
        binding.editStatus.setText(R.string.edit_loading)
        executor.execute { openVideo() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_EDITS, edits.encode())
        outState.putLong(STATE_TIME, currentUs)
    }

    private fun setupControls() {
        binding.editModeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val remove = id == R.id.editModeRemove
            binding.editFrame.mode = if (remove) EditFrameView.Mode.REMOVE else EditFrameView.Mode.ADD
            binding.editHint.setText(if (remove) R.string.edit_hint_remove else R.string.edit_hint_add)
            if (remove && facesAtUs != currentUs) loadFrame(currentUs, exact = true)
        }
        binding.editSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            currentUs = value.toLong() * 1000L
            updateTime()
            main.removeCallbacks(seekRunnable)
            main.postDelayed(seekRunnable, SEEK_DEBOUNCE_MS)
        }
        binding.editSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                main.removeCallbacks(seekRunnable)
                loadFrame(currentUs, exact = true)
            }
        })
        binding.editFrame.onRegionDrawn = { rect ->
            edits = edits.copy(added = edits.added + ManualRegion(edits.nextId(), currentUs, rect))
            refreshList()
        }
        binding.editFrame.onFaceTapped = { index -> toggleRemoved(index) }
        binding.editCompare.setOnClickListener { showCompare() }
        binding.editNextRisk.visibility = if (reviewMs.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        binding.editNextRisk.text = getString(R.string.edit_next_risk, reviewMs.size)
        binding.editNextRisk.setOnClickListener { jumpToNextReview() }
        binding.editCancel.setOnClickListener {
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
        binding.editProcess.setOnClickListener {
            setResult(
                Activity.RESULT_OK,
                Intent().setData(uri).putExtra(EXTRA_EDITS, edits.encode()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            finish()
        }
    }

    // ------------------------------------------------------------------ načtení videa a snímků

    private fun openVideo() {
        try {
            val r = MediaMetadataRetriever()
            r.setDataSource(this, uri)
            retriever = r
            durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            codedW = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            codedH = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            Log.w(TAG, "Video nejde otevřít pro náhled.", e)
            main.post { if (!isFinishing) binding.editStatus.text = getString(R.string.edit_open_failed, e.message ?: e.javaClass.simpleName) }
            return
        }
        main.post {
            if (isFinishing || isDestroyed) return@post
            binding.editSlider.valueTo = max(1f, durationMs.toFloat())
            binding.editSlider.value = (currentUs / 1000L).coerceIn(0L, max(1L, durationMs)).toFloat()
            binding.editSlider.isEnabled = durationMs > 0
            updateTime()
            loadFrame(currentUs, exact = true)
        }
    }

    /** Načte snímek v čase [timeUs]; [exact] = přesný snímek + hledání tváří (po puštění posuvníku). */
    private fun loadFrame(timeUs: Long, exact: Boolean) {
        val seq = ++requestSeq
        if (exact) binding.editStatus.setText(R.string.edit_searching)
        executor.execute {
            if (seq != requestSeq) return@execute // mezitím přišel novější požadavek
            val r = retriever ?: return@execute
            val bitmap = try {
                val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                r.getFrameAtTime(timeUs, option)?.let { upright(scaled(it)) }
            } catch (e: Exception) {
                Log.w(TAG, "Snímek pro náhled selhal.", e)
                null
            }
            val detected = if (exact && bitmap != null && seq == requestSeq) detectFaces(bitmap) else null
            val found = detected?.mapNotNull { FaceFusion.boundsOf(it) }
            main.post {
                if (isFinishing || isDestroyed || seq != requestSeq) return@post
                if (bitmap != null) {
                    binding.editFrame.setFrame(bitmap)
                    frameBitmap = bitmap
                }
                if (found != null) {
                    faces = found
                    faceLandmarks = detected.orEmpty().filter { FaceFusion.boundsOf(it) != null }
                    facesAtUs = timeUs
                    binding.editStatus.text = if (found.isEmpty()) {
                        getString(R.string.edit_faces_none)
                    } else {
                        resources.getQuantityString(R.plurals.edit_faces_found, found.size, found.size)
                    }
                } else if (!exact) {
                    faces = emptyList()
                    faceLandmarks = emptyList()
                    facesAtUs = -1L
                    binding.editStatus.text = ""
                } else if (bitmap == null) {
                    binding.editStatus.setText(R.string.edit_frame_failed)
                }
                refreshOverlay()
            }
        }
    }

    private fun scaled(src: Bitmap): Bitmap {
        val long = max(src.width, src.height)
        if (long <= PREVIEW_LONG_SIDE) return src
        val s = PREVIEW_LONG_SIDE / long.toFloat()
        val out = Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true)
        if (out !== src) src.recycle()
        return out
    }

    private fun upright(src: Bitmap): Bitmap {
        val extra = FrameUpright.extraRotation(src.width, src.height, codedW, codedH, rotation)
        if (extra == 0) return src
        val m = Matrix().apply { postRotate(extra.toFloat()) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }

    /** Stejná důkladná detekce jako „Kontrola před uložením“ u fotky (plné rozlišení, zrcadlo, dlaždice). */
    private fun detectFaces(bitmap: Bitmap): List<List<NormPoint>> {
        if (!verifierTried) {
            verifierTried = true
            verifier = FrameVerifier.create(this, SettingsStore(this).load().anonymization.sensitivity)
        }
        val v = verifier ?: return emptyList()
        return try {
            val candidates = v.detectAll(bitmap)
            VerificationMerge.merge(
                candidates,
                live = emptyList(),
                excluded = emptyList(),
                imageAspect = bitmap.width / bitmap.height.toFloat(),
                minScore = DetectionSensitivity.HIGH.secondaryMinScore,
            ).newFaces
        } catch (e: Exception) {
            Log.w(TAG, "Detekce tváří v náhledu selhala.", e)
            emptyList()
        }
    }

    // ------------------------------------------------------------------ porovnání před/po (od 2.0)

    /**
     * Náhled aktuálního snímku tak, jak ho anonymizuje zpracování: nalezené tváře (bez vyřazených)
     * a ruční oblasti aktivní v tomto čase. Jen v paměti; postavy a SPZ se v náhledu nekreslí.
     */
    private fun showCompare() {
        val frame = frameBitmap
        if (frame == null || frame.isRecycled || facesAtUs != currentUs) {
            Toast.makeText(this, R.string.edit_compare_wait, Toast.LENGTH_SHORT).show()
            loadFrame(currentUs, exact = true)
            return
        }
        val settings = SettingsStore(this).load().anonymization
        if (settings.mode == AnonymizationMode.NONE) {
            Toast.makeText(this, R.string.edit_compare_none, Toast.LENGTH_SHORT).show()
            return
        }
        val kept = faceLandmarks.withIndex().filter { (i, _) ->
            val r = faces.getOrNull(i) ?: return@filter false
            edits.removed.none { isSameMark(it, r) }
        }.map { it.value }
        val manual = edits.added.filter { it.activeAt(currentUs) }.map { it.rect }
        binding.editCompare.isEnabled = false
        executor.execute {
            val after = runCatching {
                val seed = System.currentTimeMillis()
                val tracked = kept.mapIndexed { i, lm -> FaceTracker.TrackedFace(-(i + 1), lm, 0f, 0f, held = false) }
                val regions = RegionBuilder.flatten(RegionBuilder.build(frame, tracked, settings.copy(smoothing = false), seed)) +
                    RegionBuilder.buildBoxes(frame, manual, settings, seed)
                try {
                    PhotoSaver.render(frame, regions)
                } finally {
                    for (r in regions) if (r.ownsBitmap) r.bitmap?.let { if (!it.isRecycled) it.recycle() }
                }
            }.getOrNull()
            main.post {
                binding.editCompare.isEnabled = true
                if (isFinishing || isDestroyed) {
                    after?.recycle()
                    return@post
                }
                if (after == null) {
                    binding.editStatus.setText(R.string.edit_frame_failed)
                    return@post
                }
                CompareDialog.show(
                    this, before = frame, after = after,
                    positiveText = null, negativeText = R.string.offline_close,
                    recycleBefore = false, recycleAfter = true,
                    onPositive = null,
                )
            }
        }
    }

    // ------------------------------------------------------------------ úpravy

    private fun toggleRemoved(index: Int) {
        val rect = faces.getOrNull(index) ?: return
        val existing = edits.removed.firstOrNull { isSameMark(it, rect) }
        edits = if (existing != null) {
            edits.copy(removed = edits.removed - existing)
        } else {
            edits.copy(removed = edits.removed + ExclusionMark(edits.nextId(), currentUs, rect))
        }
        refreshList()
    }

    private fun isSameMark(mark: ExclusionMark, rect: FloatRect): Boolean =
        mark.timeUs == facesAtUs && ExclusionBinder.match(mark.rect, rect) > 0f

    private fun refreshOverlay() {
        val faceViews = if (facesAtUs == currentUs) {
            faces.map { f -> EditFrameView.Face(f, edits.removed.any { isSameMark(it, f) }) }
        } else {
            emptyList()
        }
        val manual = edits.added.filter { it.activeAt(currentUs) }.map {
            EditFrameView.Manual(it.rect, getString(R.string.edit_region_short, it.id), it.startUs == currentUs)
        }
        binding.editFrame.setOverlay(faceViews, manual)
    }

    private fun refreshList() {
        val group = binding.editList
        group.removeAllViews()
        for (a in edits.added) {
            val text = if (a.endUs == Long.MAX_VALUE) {
                getString(R.string.edit_item_region, a.id, fmt(a.startUs))
            } else {
                getString(R.string.edit_item_region_until, a.id, fmt(a.startUs), fmt(a.endUs))
            }
            group.addView(chip(text, onClick = { seekTo(a.startUs) }, onLong = { setEnd(a) }) {
                edits = edits.copy(added = edits.added - a)
                refreshList()
            })
        }
        for (r in edits.removed) {
            group.addView(chip(getString(R.string.edit_item_removed, r.id, fmt(r.timeUs)), onClick = { seekTo(r.timeUs) }, onLong = null) {
                edits = edits.copy(removed = edits.removed - r)
                refreshList()
            })
        }
        // Bez úprav nápověda, s úpravami tip k ovládání seznamu (klepnout = skok, podržet = konec, × = smazat).
        binding.editEmpty.setText(if (edits.isEmpty) R.string.edit_list_empty else R.string.edit_list_tip)
        refreshOverlay()
    }

    /** Dlouhé podržení oblasti: konec oblasti v aktuálním okamžiku (znovu = až do konce videa). */
    private fun setEnd(a: ManualRegion) {
        val end = if (a.endUs != Long.MAX_VALUE || currentUs <= a.startUs) Long.MAX_VALUE else currentUs
        edits = edits.copy(added = edits.added.map { if (it.id == a.id) it.copy(endUs = end) else it })
        refreshList()
    }

    private fun chip(text: String, onClick: () -> Unit, onLong: (() -> Unit)?, onClose: () -> Unit): Chip =
        Chip(this).apply {
            this.text = text
            isCloseIconVisible = true
            closeIconContentDescription = getString(R.string.edit_item_delete)
            setOnCloseIconClickListener { onClose() }
            setOnClickListener { onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }

    /** Skok na další úsek z reportu po aktuální poloze (po posledním znovu od prvního). */
    private fun jumpToNextReview() {
        if (reviewMs.isEmpty()) return
        val nowMs = currentUs / 1000L
        val next = reviewMs.firstOrNull { it - REVIEW_LEAD_MS > nowMs + 200L } ?: reviewMs.first()
        seekTo(max(0L, next - REVIEW_LEAD_MS) * 1000L)
    }

    private fun seekTo(us: Long) {
        currentUs = us
        binding.editSlider.value = (us / 1000L).coerceIn(0L, max(1L, durationMs)).toFloat()
        updateTime()
        loadFrame(us, exact = true)
    }

    private fun updateTime() {
        binding.editTime.text = getString(R.string.edit_time, fmt(currentUs), fmt(durationMs * 1000L))
        refreshOverlay()
    }

    private fun fmt(us: Long): String {
        val s = (us / 1_000_000L).coerceAtLeast(0)
        val tenths = (us / 100_000L) % 10
        return "%d:%02d.%d".format(s / 60, s % 60, tenths)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        requestSeq++
        executor.execute {
            runCatching { retriever?.release() }
            retriever = null
            runCatching { verifier?.close() }
            verifier = null
        }
        executor.shutdown()
    }

    /** Kontrakt pro registerForActivityResult: vstup = video, výstup = úpravy (null = zrušeno). */
    class Contract : ActivityResultContract<Uri, Pair<Uri, VideoEdits>?>() {
        override fun createIntent(context: Context, input: Uri): Intent =
            Intent(context, VideoEditActivity::class.java).setData(input).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        override fun parseResult(resultCode: Int, intent: Intent?): Pair<Uri, VideoEdits>? {
            if (resultCode != Activity.RESULT_OK) return null
            val data = intent?.data ?: return null
            return data to VideoEdits.decode(intent.getStringExtra(EXTRA_EDITS))
        }
    }

    /**
     * Kontrakt „zkontrolovat podle reportu“ (od 2.1): vstup = původní video + report; editor se otevře na prvním
     * úseku k ověření a tlačítko „Další pochybné místo“ prochází ostatní. Výstup je stejný jako u [Contract].
     */
    class ReviewContract : ActivityResultContract<Pair<Uri, ProcessingReport>, Pair<Uri, VideoEdits>?>() {
        override fun createIntent(context: Context, input: Pair<Uri, ProcessingReport>): Intent {
            val times = ReportFormat.reviewTimes(input.second)
            return Intent(context, VideoEditActivity::class.java)
                .setData(input.first)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(EXTRA_REVIEW_MS, times)
                .putExtra(EXTRA_START_MS, times.firstOrNull() ?: 0L)
        }

        override fun parseResult(resultCode: Int, intent: Intent?): Pair<Uri, VideoEdits>? =
            Contract().parseResult(resultCode, intent)
    }

    companion object {
        private const val TAG = "VideoEdit"
        const val EXTRA_EDITS = "com.example.faceanonymizer.extra.EDITS"
        const val EXTRA_REVIEW_MS = "com.example.faceanonymizer.extra.REVIEW_MS"
        const val EXTRA_START_MS = "com.example.faceanonymizer.extra.START_MS"

        /** Kolik ms před úsekem z reportu se editor zastaví (aby šlo vidět, co mu předcházelo). */
        private const val REVIEW_LEAD_MS = 400L
        private const val STATE_EDITS = "edits"
        private const val STATE_TIME = "time"
        private const val SEEK_DEBOUNCE_MS = 120L
        private const val PREVIEW_LONG_SIDE = 1280
    }
}
