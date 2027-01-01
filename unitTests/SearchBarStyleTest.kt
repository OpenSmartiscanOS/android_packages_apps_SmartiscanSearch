package org.smartiscan.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBarStyleTest {
    @Test fun unchangedBarHeight() {
        assertEquals(120, SearchBarStyle.HEIGHT)
    }

    @Test fun referenceShadowHeight() {
        // A11 title_bar_shadow_height is 14dp at 400dpi.
        assertEquals(14 * 400 / 160, SearchBarStyle.SHADOW_HEIGHT)
    }

    @Test fun referenceDividerHeight() {
        // A11 bar_divider_height is 0.67dp and uses getDimensionPixelSize.
        assertEquals(0.67f * 400 / 160, SearchBarStyle.DIVIDER_HEIGHT, 0.0001f)
    }

    @Test fun referenceDrawOrderAndFallback() {
        assertEquals(0.1f, SearchBarStyle.DRAW_ORDER_ELEVATION, 0f)
        assertEquals(5f, SearchBarStyle.FALLBACK_SHADOW_ELEVATION, 0f)
    }
}
