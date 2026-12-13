package com.example.faceanonymizer

import android.content.Context
import android.content.SharedPreferences

/** Ukládá [PersistedSettings] do SharedPreferences (bez další závislosti). */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): PersistedSettings = try {
        SettingsCodec.decode(prefs.all)
    } catch (_: Exception) {
        PersistedSettings()
    }

    fun save(settings: PersistedSettings) {
        val editor = prefs.edit().clear()
        for ((key, value) in SettingsCodec.encode(settings)) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
            }
        }
        editor.apply()
    }

    private companion object {
        const val FILE = "face_anonymizer_settings"
    }
}
