package com.notesalternative.app

import com.notesalternative.app.data.AppUpdateManager
import com.notesalternative.app.data.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionComparatorTest {

    @Test
    fun ordersZeroPointNumericVersionsCorrectly() {
        assertTrue(VersionComparator.isNewer("0.2", "0.1"))
        assertTrue(VersionComparator.isNewer("0.4", "0.1"))
        assertTrue(VersionComparator.isNewer("0.11", "0.4"))
        assertTrue(VersionComparator.isNewer("0.103", "0.11"))
        assertTrue(VersionComparator.isNewer("v0.103", "0.102"))
        assertFalse(VersionComparator.isNewer("0.4", "0.11"))
        assertFalse(VersionComparator.isNewer("v0.1", "0.1"))
        assertEquals(0, VersionComparator.compare("v0.11", "0.11"))
    }

    @Test
    fun sanitizesGitHubRepoSlugs() {
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.sanitizeRepoSlug("theunseen357/notes-alternative"),
        )
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.sanitizeRepoSlug("https://github.com/theunseen357/notes-alternative.git"),
        )
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.sanitizeRepoSlug("github.com/theunseen357/notes-alternative/"),
        )
        assertEquals(null, AppUpdateManager.sanitizeRepoSlug("invalid-only-one-part"))
    }

    @Test
    fun migratesLegacyInkcraftRepoToNotesAlternative() {
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.resolveMigratedRepo("theunseen357/inkcraft"),
        )
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.resolveMigratedRepo("https://github.com/theunseen357/inkcraft.git"),
        )
        assertEquals(
            "theunseen357/notes-alternative",
            AppUpdateManager.resolveMigratedRepo(null),
        )
        assertEquals(
            "someone/custom-fork",
            AppUpdateManager.resolveMigratedRepo("someone/custom-fork"),
        )
    }
}
