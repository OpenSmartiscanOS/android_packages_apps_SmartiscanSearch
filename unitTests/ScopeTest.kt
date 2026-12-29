package org.smartiscan.search

import org.junit.Assert.*
import org.junit.Test

class ScopeTest {
    private val all = Source.values().toList()
    private val prefs = Preferences(all, 127, false, 775, true, true)
    private val keys = all.map { it.name + ":42" }

    @Test fun disableAndRevokeEach() {
        for (source in all) {
            val enabled = prefs.copy(enabled = 127 xor (1 shl source.ordinal)).sources { true }
            val granted = prefs.sources { it != source }
            assertEquals(all - source, enabled)
            assertEquals(enabled, granted)
            val clean = Recent.keep(keys, granted)
            assertEquals(keys - (source.name + ":42"), clean)
            assertEquals(clean, Recent.keep(clean, all))
        }
    }
    @Test fun orderAndDuplicates() {
        assertEquals(all, Preferences.order(null))
        assertEquals(all.reversed(), Preferences.order(all.reversed().joinToString(",") { it.name }))
        assertEquals(listOf(Source.MAIL) + (all - Source.MAIL), Preferences.order("MAIL,UNKNOWN,MAIL"))
    }
    @Test fun limitAndMalformed() {
        val expected = (0..20).map { "NOTES:" + it }
        assertEquals(expected.take(12), Recent.keep(listOf("SMS:", "APPS", "BAD:1", expected[0]) + expected, all))
        assertEquals(emptyList<String>(), Recent.keep(keys, emptyList()))
    }
    @Test fun onlyReviewedIds() {
        assertEquals(setOf("search.settings.apps", "search.settings.history", "search.settings.slide",
            "search.settings.pop", "search.voice.voice"), quickSettings)
        assertFalse("search.settings.apps/other" in quickSettings)
    }
}
