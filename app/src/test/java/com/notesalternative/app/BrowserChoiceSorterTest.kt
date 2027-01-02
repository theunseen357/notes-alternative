package com.notesalternative.app

import com.notesalternative.app.model.BrowserChoiceSorter
import com.notesalternative.app.model.BrowserChoiceSorter.BrowserCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserChoiceSorterTest {

    @Test
    fun deduplicateAndSort_putsModernBrowsersAboveNeoBrowserAndRemovesDuplicates() {
        val input = listOf(
            BrowserCandidate("NeoBrowser", "com.onyx.neobrowser", "com.onyx.neobrowser.Main"),
            BrowserCandidate("Via", "mark.via.gp", "mark.via.gp.Main"),
            BrowserCandidate("Firefox", "org.mozilla.firefox", "org.mozilla.firefox.App"),
            BrowserCandidate("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main"),
            BrowserCandidate("Chrome (Dup)", "com.android.chrome", "com.google.android.apps.chrome.Alias"),
            BrowserCandidate("EinkBro", "info.plateaukao.einkbro", "info.plateaukao.einkbro.Main"),
            BrowserCandidate("Self", "com.notesalternative.app", "com.notesalternative.app.ui.LibraryActivity"),
        )
        val sorted = BrowserChoiceSorter.deduplicateAndSort(input, ownPackageName = "com.notesalternative.app")

        assertEquals(5, sorted.size)
        // Preferred browsers first (alphabetical: Chrome, EinkBro, Firefox)
        assertEquals("com.android.chrome", sorted[0].packageName)
        assertEquals("info.plateaukao.einkbro", sorted[1].packageName)
        assertEquals("org.mozilla.firefox", sorted[2].packageName)
        // Other neutral browsers next
        assertEquals("mark.via.gp", sorted[3].packageName)
        // Onyx NeoBrowser always last
        assertEquals("com.onyx.neobrowser", sorted[4].packageName)

        assertTrue(BrowserChoiceSorter.isPreferredBrowser(sorted[0]))
        assertTrue(BrowserChoiceSorter.isDeprioritizedBrowser(sorted[4]))
        assertFalse(BrowserChoiceSorter.isDeprioritizedBrowser(sorted[1]))
    }

    @Test
    fun deduplicateAndSort_preservesFrozenBrowserAndPrefersEnabledEntry() {
        val input = listOf(
            BrowserCandidate("Firefox", "org.mozilla.firefox", "org.mozilla.fenix.App", isFrozen = true),
            BrowserCandidate("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main", isFrozen = true),
            BrowserCandidate("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main", isFrozen = false),
            BrowserCandidate("NeoBrowser", "com.onyx.neobrowser", "com.onyx.neobrowser.Main", isFrozen = false),
        )
        val sorted = BrowserChoiceSorter.deduplicateAndSort(input)
        assertEquals(3, sorted.size)
        // Active Chrome first, frozen Firefox second (still shown!), NeoBrowser last
        assertEquals("com.android.chrome", sorted[0].packageName)
        assertFalse(sorted[0].isFrozen)
        assertEquals("org.mozilla.firefox", sorted[1].packageName)
        assertTrue(sorted[1].isFrozen)
        assertEquals("com.onyx.neobrowser", sorted[2].packageName)
    }

    @Test
    fun formatUrlPreview_stripsSchemeAndTruncatesCleanly() {
        assertEquals(
            "console.cloud.google.com/auth/overview",
            BrowserChoiceSorter.formatUrlPreview("https://console.cloud.google.com/auth/overview/"),
        )
        val longUrl = "https://accounts.google.com/o/oauth2/v2/auth?client_id=1234567890&redirect_uri=foo&scope=drive.file"
        val preview = BrowserChoiceSorter.formatUrlPreview(longUrl, maxChars = 40)
        assertTrue(preview.length <= 40)
        assertTrue(preview.endsWith("\u2026"))
    }
}
