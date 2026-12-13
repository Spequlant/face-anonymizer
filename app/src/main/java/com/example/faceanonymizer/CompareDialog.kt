package com.example.faceanonymizer

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import com.example.faceanonymizer.databinding.DialogCompareBinding

/**
 * Celoobrazovkové porovnání před/po (od 2.0). Bitmapy jsou jen v paměti; po zavření se uvolní
 * (podle [recycleBefore] / [recycleAfter]). [onPositive] = null skryje kladné tlačítko (jen náhled).
 */
object CompareDialog {
    fun show(
        context: Context,
        before: Bitmap,
        after: Bitmap,
        positiveText: Int?,
        negativeText: Int,
        recycleBefore: Boolean,
        recycleAfter: Boolean,
        onPositive: (() -> Unit)?,
        onNegative: () -> Unit = {},
    ): Dialog {
        val binding = DialogCompareBinding.inflate(android.view.LayoutInflater.from(context))
        val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(binding.root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(androidx.core.content.ContextCompat.getColor(context, R.color.slate)),
        )
        binding.compareView.setImages(before, after)
        var decided = false
        if (positiveText != null && onPositive != null) {
            binding.comparePositive.setText(positiveText)
            binding.comparePositive.setOnClickListener {
                decided = true
                onPositive()
                dialog.dismiss()
            }
        } else {
            binding.comparePositive.visibility = View.GONE
        }
        binding.compareNegative.setText(negativeText)
        binding.compareNegative.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener {
            binding.compareView.setImages(null, null)
            if (!decided) onNegative()
            if (recycleBefore && !before.isRecycled) before.recycle()
            if (recycleAfter && !after.isRecycled) after.recycle()
        }
        dialog.show()
        return dialog
    }
}
