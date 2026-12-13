package com.example.faceanonymizer

import android.app.Application

/** Aplikace (od 2.0.1): jen instaluje zápis nezachycených výjimek do souboru (Nastavení → Poslední chyba). */
class FaceAnonymizerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
