package com.notesalternative.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTabNavigationTest {

    @Test
    fun `resolveInitialEditorTab defaults to PAGE and preserves valid saved tab`() {
        assertEquals(EditorSettingsTab.PAGE, SettingsTabNavigation.resolveInitialEditorTab(null))
        assertEquals(EditorSettingsTab.DISPLAY, SettingsTabNavigation.resolveInitialEditorTab(EditorSettingsTab.DISPLAY))
        assertEquals(EditorSettingsTab.TOOLS, SettingsTabNavigation.resolveInitialEditorTab(EditorSettingsTab.TOOLS))
    }

    @Test
    fun `resolveInitialStorageTab never lands on hidden tabs in editor compact mode`() {
        assertEquals(
            listOf(
                StorageSettingsTab.GENERAL,
                StorageSettingsTab.FOLDERS,
                StorageSettingsTab.CLOUD,
                StorageSettingsTab.SYSTEM,
            ),
            SettingsTabNavigation.visibleStorageTabs(editorCompactMode = false),
        )
        assertEquals(
            listOf(StorageSettingsTab.FOLDERS, StorageSettingsTab.SYSTEM),
            SettingsTabNavigation.visibleStorageTabs(editorCompactMode = true),
        )

        // Library mode allows all 4 tabs
        assertEquals(
            StorageSettingsTab.CLOUD,
            SettingsTabNavigation.resolveInitialStorageTab(StorageSettingsTab.CLOUD, editorCompactMode = false),
        )
        assertEquals(
            StorageSettingsTab.GENERAL,
            SettingsTabNavigation.resolveInitialStorageTab(null, editorCompactMode = false),
        )

        // Editor compact mode falls back to FOLDERS when GENERAL or CLOUD was passed
        assertEquals(
            StorageSettingsTab.FOLDERS,
            SettingsTabNavigation.resolveInitialStorageTab(StorageSettingsTab.GENERAL, editorCompactMode = true),
        )
        assertEquals(
            StorageSettingsTab.FOLDERS,
            SettingsTabNavigation.resolveInitialStorageTab(StorageSettingsTab.CLOUD, editorCompactMode = true),
        )
        assertEquals(
            StorageSettingsTab.SYSTEM,
            SettingsTabNavigation.resolveInitialStorageTab(StorageSettingsTab.SYSTEM, editorCompactMode = true),
        )
    }

    @Test
    fun `EinkSwitchMetrics stays centered and unclipped across container sizes and scales`() {
        val densities = listOf(2.0f, 2.3f, 2.56f)
        val containersDp = listOf(46 to 26, 52 to 28, 62 to 32, 64 to 32, 24 to 14)

        for (d in densities) {
            for ((wDp, hDp) in containersDp) {
                val wPx = (wDp * d).toInt()
                val hPx = (hDp * d).toInt()
                val off = EinkSwitchMetrics.compute(wPx, hPx, d, enabled = false)
                val on = EinkSwitchMetrics.compute(wPx, hPx, d, enabled = true)

                // Track stays strictly within container bounds
                assertTrue("trackLeft >= 0 for $wDp x $hDp @ $d", off.trackLeft >= -0.01f)
                assertTrue("trackTop >= 0 for $wDp x $hDp @ $d", off.trackTop >= -0.01f)
                assertTrue("trackRight <= wPx for $wDp x $hDp @ $d", off.trackRight <= wPx + 0.01f)
                assertTrue("trackBottom <= hPx for $wDp x $hDp @ $d", off.trackBottom <= hPx + 0.01f)

                // Track is horizontally & vertically centered
                assertEquals(wPx * 0.5f, (on.trackLeft + on.trackRight) * 0.5f, 0.5f)
                assertEquals(hPx * 0.5f, (on.trackTop + on.trackBottom) * 0.5f, 0.5f)

                // ON thumb is strictly to the right of OFF thumb, same vertical center
                assertTrue("ON thumb X > OFF thumb X", on.thumbCenterX > off.thumbCenterX)
                assertEquals(off.thumbCenterY, on.thumbCenterY, 0.01f)

                // Circular thumb fits inside the pill track with positive padding
                assertTrue(off.thumbRadius > 0f)
                assertTrue(on.thumbRadius > 0f)
                assertTrue(on.thumbCenterX + on.thumbRadius < on.trackRight)
                assertTrue(off.thumbCenterX - off.thumbRadius > off.trackLeft)
            }
        }
    }
}
