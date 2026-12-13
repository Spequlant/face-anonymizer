package com.example.faceanonymizer

import android.app.RecoverableSecurityException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateFormat
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.faceanonymizer.databinding.ActivityHistoryBinding
import com.example.faceanonymizer.databinding.ItemHistoryBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Date
import java.util.concurrent.Executors

/**
 * Historie zpracování (od 2.0): otevřít, sdílet, znovu exportovat jiným režimem (jen když je originál
 * pořád dostupný), smazat soubor, odebrat záznam, vymazat celou historii. Náhledy se kreslí jen
 * z anonymizovaných výstupů a drží se v paměti.
 */
class HistoryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityHistoryBinding
    private lateinit var store: HistoryStore
    private var entries: List<HistoryEntry> = emptyList()
    private val thumbs = HashMap<Long, Bitmap?>()
    private val io = Executors.newSingleThreadExecutor()
    private var pendingDelete: HistoryEntry? = null

    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val entry = pendingDelete ?: return@registerForActivityResult
        pendingDelete = null
        if (result.resultCode == RESULT_OK) {
            // Android 10: po povolení je potřeba mazání zopakovat; 11+ už soubor smazal systém.
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) runCatching { contentResolver.delete(Uri.parse(entry.outputUri), null, null) }
            removeEntry(entry)
            Toast.makeText(this, R.string.history_deleted, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = AppHistory.store(this)
        binding.historyList.adapter = adapter
        binding.historyList.setOnItemClickListener { _, view, position, _ -> showActions(view, entries[position]) }
        binding.historyClear.setOnClickListener { confirmClear() }
        reload()
    }

    override fun onDestroy() {
        io.shutdownNow()
        thumbs.values.forEach { it?.recycle() }
        thumbs.clear()
        super.onDestroy()
    }

    private fun reload() {
        entries = store.load()
        binding.historyEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        binding.historyList.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        binding.historyClear.isEnabled = entries.isNotEmpty()
        adapter.notifyDataSetChanged()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int): Long = entries[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView?.tag as? ItemHistoryBinding ?: ItemHistoryBinding.inflate(layoutInflater, parent, false).also {
                it.root.tag = it
            }
            val e = entries[position]
            val kind = getString(if (e.video) R.string.history_kind_video else R.string.history_kind_photo)
            val time = DateFormat.getMediumDateFormat(this@HistoryActivity).format(Date(e.timeMs)) + " " +
                DateFormat.getTimeFormat(this@HistoryActivity).format(Date(e.timeMs))
            row.historyLine1.text = getString(R.string.history_line1, kind, time)
            row.historyLine2.text = SettingsSummary.describe(this@HistoryActivity, SettingsLine.decode(e.settings))
            row.historyLine3.text = getString(
                when {
                    e.origin == HistoryOrigin.CAMERA -> R.string.history_source_camera
                    e.sourceUri == null -> R.string.history_source_none
                    else -> R.string.history_source_kept
                },
            )
            val thumb = thumbs[e.id]
            if (thumb != null) {
                row.historyThumb.setPadding(0, 0, 0, 0)
                row.historyThumb.setImageBitmap(thumb)
            } else {
                val pad = (12 * resources.displayMetrics.density).toInt()
                row.historyThumb.setPadding(pad, pad, pad, pad)
                row.historyThumb.setImageResource(if (e.video) R.drawable.ic_video_library else R.drawable.ic_stat_anon)
                if (!thumbs.containsKey(e.id)) loadThumb(e)
            }
            row.root.contentDescription = row.historyLine1.text.toString() + ", " + row.historyLine2.text
            return row.root
        }
    }

    /** Náhled z anonymizovaného VÝSTUPU (nikdy z originálu), jen v paměti. */
    private fun loadThumb(e: HistoryEntry) {
        thumbs[e.id] = null
        io.execute {
            val bmp = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(Uri.parse(e.outputUri), Size(THUMB_PX, THUMB_PX), null)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                runOnUiThread {
                    if (isDestroyed) {
                        bmp.recycle()
                    } else {
                        thumbs[e.id] = bmp
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }
    }

    private fun showActions(anchor: View, e: HistoryEntry) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, ACTION_OPEN, 0, R.string.offline_open)
        menu.menu.add(0, ACTION_SHARE, 1, R.string.offline_share)
        menu.menu.add(0, ACTION_REEXPORT, 2, R.string.history_reexport)
        menu.menu.add(0, ACTION_DELETE, 3, R.string.history_delete_file)
        menu.menu.add(0, ACTION_FORGET, 4, R.string.history_forget)
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                ACTION_OPEN -> open(e)
                ACTION_SHARE -> share(e)
                ACTION_REEXPORT -> reExport(e)
                ACTION_DELETE -> confirmDelete(e)
                ACTION_FORGET -> removeEntry(e)
            }
            true
        }
        menu.show()
    }

    private fun open(e: HistoryEntry) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(e.outputUri), e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } catch (_: Exception) {
            Toast.makeText(this, R.string.history_missing, Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(e: HistoryEntry) {
        val result = ItemResult(Uri.parse(e.outputUri), e.video, Uri.parse(e.outputUri), e.location)
        startActivity(ShareResults.chooser(this, listOf(result)))
    }

    private fun reExport(e: HistoryEntry) {
        val reason = when {
            e.origin == HistoryOrigin.CAMERA -> R.string.history_reexport_camera
            e.sourceUri == null -> R.string.history_reexport_no_source
            !AppHistory.sourceReadable(this, e.sourceUri) -> R.string.history_reexport_gone
            else -> null
        }
        if (reason != null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_reexport)
                .setMessage(reason)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_SHORT).show()
            return
        }
        val modes = AnonymizationMode.entries.filter { it != AnonymizationMode.NONE }
        val previous = SettingsLine.decode(e.settings)
        val labels = modes.map { getString(SettingsSummary.modeLabel(it)) }.toTypedArray()
        var chosen = modes.indexOf(previous.mode).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.history_reexport_mode)
            .setSingleChoiceItems(labels, chosen) { _, which -> chosen = which }
            .setPositiveButton(R.string.share_process) { _, _ ->
                // Nastavení jako tehdy, jen jiný režim (maska z galerie se nepamatuje → emoji).
                val settings = previous.copy(mode = modes[chosen]).let {
                    if (it.mode == AnonymizationMode.MASK_IMAGE) it.copy(mode = AnonymizationMode.EMOJI) else it
                }
                try {
                    if (OfflineJob.state is OfflineJob.State.Done) OfflineJob.acknowledge()
                    OfflineJob.startedFromShare = false
                    VideoAnonymizeService.startBatch(this, listOf(Uri.parse(e.sourceUri) to e.video), settings, e.origin)
                    Toast.makeText(this, R.string.history_reexport_started, Toast.LENGTH_SHORT).show()
                    finish()
                } catch (ex: Exception) {
                    Toast.makeText(this, getString(R.string.offline_start_failed, ex.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.offline_choice_cancel, null)
            .show()
    }

    private fun confirmDelete(e: HistoryEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.history_delete_file)
            .setMessage(getString(R.string.history_delete_confirm, e.location))
            .setPositiveButton(R.string.history_delete_yes) { _, _ -> deleteFile(e) }
            .setNegativeButton(R.string.offline_choice_cancel, null)
            .show()
    }

    private fun deleteFile(e: HistoryEntry) {
        val uri = Uri.parse(e.outputUri)
        try {
            val n = contentResolver.delete(uri, null, null)
            removeEntry(e)
            Toast.makeText(this, if (n > 0) R.string.history_deleted else R.string.history_missing, Toast.LENGTH_SHORT).show()
        } catch (sec: SecurityException) {
            // Soubor nepatří aplikaci (např. po přeinstalaci): systém se zeptá uživatele.
            val sender = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender
                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && sec is RecoverableSecurityException -> sec.userAction.actionIntent.intentSender
                else -> null
            }
            if (sender != null) {
                pendingDelete = e
                deleteRequest.launch(IntentSenderRequest.Builder(sender).build())
            } else {
                Toast.makeText(this, R.string.history_delete_failed, Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.history_delete_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun removeEntry(e: HistoryEntry) {
        store.remove(e.id)
        if (entries.none { it.id != e.id && it.sourceUri == e.sourceUri }) AppHistory.release(this, e.sourceUri)
        thumbs.remove(e.id)?.recycle()
        reload()
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.history_clear)
            .setMessage(R.string.history_clear_confirm)
            .setPositiveButton(R.string.history_clear_yes) { _, _ ->
                for (e in entries) AppHistory.release(this, e.sourceUri)
                store.clear()
                thumbs.values.forEach { it?.recycle() }
                thumbs.clear()
                reload()
            }
            .setNegativeButton(R.string.offline_choice_cancel, null)
            .show()
    }

    companion object {
        private const val THUMB_PX = 160
        private const val ACTION_OPEN = 1
        private const val ACTION_SHARE = 2
        private const val ACTION_REEXPORT = 3
        private const val ACTION_DELETE = 4
        private const val ACTION_FORGET = 5
    }
}
