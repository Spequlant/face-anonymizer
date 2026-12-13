package com.example.faceanonymizer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.faceanonymizer.databinding.DialogCrashReportBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * „Poslední chyba“ (od 2.0.1): text s posledním pádem / ošetřenou chybou / stopou zpracování / důvody ukončení
 * procesu. Jde zkopírovat nebo sdílet (uživatel sám vybere, komu), aby šlo poslat stacktrace bez počítače.
 */
object CrashReportDialog {
    fun show(activity: AppCompatActivity) {
        val binding = DialogCrashReportBinding.inflate(LayoutInflater.from(activity))
        val report = try {
            CrashReporter.fullReport(activity)
        } catch (e: Throwable) {
            "Zprávu se nepodařilo sestavit: $e"
        }
        binding.crashText.text = report.ifEmpty { activity.getString(R.string.last_error_none) }
        val plateDisabled = CrashReporter.anySafeguardActive(activity)
        binding.crashReenablePlate.visibility = if (plateDisabled) View.VISIBLE else View.GONE
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.last_error_title)
            .setView(binding.root)
            .setNegativeButton(R.string.last_error_close, null)
            .create()
        binding.crashCopy.setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Face Anonymizer – poslední chyba", binding.crashText.text))
            Toast.makeText(activity, R.string.last_error_copied, Toast.LENGTH_SHORT).show()
        }
        binding.crashShare.setOnClickListener {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Face Anonymizer ${BuildConfig.VERSION_NAME} – poslední chyba")
                .putExtra(Intent.EXTRA_TEXT, binding.crashText.text.toString())
            runCatching { activity.startActivity(Intent.createChooser(send, activity.getString(R.string.last_error_share))) }
        }
        binding.crashClear.setOnClickListener {
            CrashReporter.clear(activity)
            binding.crashText.setText(R.string.last_error_none)
            Toast.makeText(activity, R.string.last_error_cleared, Toast.LENGTH_SHORT).show()
        }
        binding.crashReenablePlate.setOnClickListener {
            CrashReporter.resetSafeguards(activity)
            binding.crashReenablePlate.visibility = View.GONE
            Toast.makeText(activity, R.string.last_error_plate_reenabled, Toast.LENGTH_LONG).show()
        }
        dialog.show()
    }
}
