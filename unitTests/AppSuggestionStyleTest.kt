package org.smartiscan.search

import org.junit.Assert.assertEquals
import org.junit.Test

class AppSuggestionStyleTest {
    @Test fun referenceIconSize() {
        // A11's recommend_app_size is 42 dp on its 400 dpi reference screen.
        assertEquals(105, AppSuggestionStyle.ICON_SIZE)
        assertEquals(42 * 400 / 160, AppSuggestionStyle.ICON_SIZE)
    }

    @Test fun recommendationTitleWeight() {
        assertEquals(700, AppSuggestionStyle.TITLE_WEIGHT)
    }
}
