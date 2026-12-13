package com.example.faceanonymizer

import android.content.Context

/** Text reportu jistoty detekce pro dialogy a oznámení (od 2.1). */
object ReportFormat {
    /**
     * Souhrn pro uživatele: počet nalezených tváří a kolik úseků stojí za ověření. Prázdný řetězec, když
     * report nic nezaznamenal (např. video bez snímků). Není to záruka, že nic neuniklo – jen důkaz, kde si
     * automatika nebyla jistá.
     */
    fun summary(context: Context, report: ProcessingReport?): String {
        if (report == null || report.frames == 0) return ""
        val review = report.reviewSegments
        return buildString {
            append(context.getString(R.string.report_faces, report.faceTracks))
            if (review.isEmpty()) {
                append(' ').append(context.getString(R.string.report_clean))
            } else {
                append(' ').append(
                    context.getString(
                        R.string.report_review,
                        review.size,
                        ProcessingReport.formatTime(report.firstReviewMs ?: 0L),
                    ),
                )
                val inferred = review.count { it.kind == RiskKind.INFERRED_EXCLUSION }
                if (inferred > 0) append("\n").append(context.getString(R.string.report_inferred, inferred))
            }
        }
    }

    /** Časy začátků úseků k ověření (ms) pro editor. */
    fun reviewTimes(report: ProcessingReport?): LongArray =
        report?.reviewSegments?.map { it.startMs }?.distinct()?.sorted()?.toLongArray() ?: LongArray(0)
}
