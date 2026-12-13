package com.example.faceanonymizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowExcludedSettingsTest {
    @Test
    fun settingRoundTripsThroughCodecAndSettingsLine() {
        val a = AnonymizationSettings(followExcluded = true)
        assertTrue(SettingsCodec.decode(SettingsCodec.encode(PersistedSettings(anonymization = a))).anonymization.followExcluded)
        assertTrue(SettingsLine.decode(SettingsLine.encode(a)).followExcluded)
        assertFalse(SettingsCodec.decode(emptyMap<String, Any>()).anonymization.followExcluded)
    }
}
