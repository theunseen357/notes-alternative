package com.notesalternative.app.model

import kotlin.math.min

/**
 * Navigation state & pure geometry helpers for the Split-Sidebar Paper Editorial Settings sheets
 * and pure-Canvas monochrome E-Ink pill switches.
 */
enum class EditorSettingsTab {
    PAGE,
    WRITING,
    DISPLAY,
    TOOLS,
}

enum class StorageSettingsTab {
    GENERAL,
    FOLDERS,
    CLOUD,
    SYSTEM,
}

object SettingsTabNavigation {

    @Volatile
    var lastEditorTab: EditorSettingsTab = EditorSettingsTab.PAGE

    @Volatile
    var lastLibraryStorageTab: StorageSettingsTab = StorageSettingsTab.GENERAL

    @Volatile
    var lastEditorStorageTab: StorageSettingsTab = StorageSettingsTab.FOLDERS

    fun resolveInitialEditorTab(saved: EditorSettingsTab? = lastEditorTab): EditorSettingsTab =
        saved ?: EditorSettingsTab.PAGE

    fun visibleStorageTabs(editorCompactMode: Boolean): List<StorageSettingsTab> =
        if (editorCompactMode) {
            listOf(StorageSettingsTab.FOLDERS, StorageSettingsTab.SYSTEM)
        } else {
            listOf(
                StorageSettingsTab.GENERAL,
                StorageSettingsTab.FOLDERS,
                StorageSettingsTab.CLOUD,
                StorageSettingsTab.SYSTEM,
            )
        }

    fun resolveInitialStorageTab(
        saved: StorageSettingsTab?,
        editorCompactMode: Boolean,
    ): StorageSettingsTab {
        val visible = visibleStorageTabs(editorCompactMode)
        return if (saved != null && saved in visible) saved else visible.first()
    }
}

/**
 * Pure geometry calculation for our crisp monochrome E-Ink pill switch (track + circular thumb).
 * Ensures the pill stays cleanly proportioned and the thumb remains a true circle inside any
 * button container dimensions across Standard, Large, and Extra Large UI scales.
 */
data class EinkSwitchGeometry(
    val trackLeft: Float,
    val trackTop: Float,
    val trackRight: Float,
    val trackBottom: Float,
    val cornerRadius: Float,
    val strokeWidth: Float,
    val thumbCenterX: Float,
    val thumbCenterY: Float,
    val thumbRadius: Float,
)

object EinkSwitchMetrics {
    const val PREFERRED_WIDTH_DP = 44f
    const val PREFERRED_HEIGHT_DP = 24f

    fun compute(
        boundsWidthPx: Int,
        boundsHeightPx: Int,
        density: Float,
        enabled: Boolean,
    ): EinkSwitchGeometry {
        val safeDensity = density.coerceAtLeast(0.5f)
        val w = boundsWidthPx.coerceAtLeast(1).toFloat()
        val h = boundsHeightPx.coerceAtLeast(1).toFloat()

        val targetW = PREFERRED_WIDTH_DP * safeDensity
        val targetH = PREFERRED_HEIGHT_DP * safeDensity
        val scale = min(1f, min(w / targetW, h / targetH))

        val pillW = (targetW * scale).coerceAtLeast(4f)
        val pillH = (targetH * scale).coerceAtLeast(4f)

        val left = (w - pillW) * 0.5f
        val top = (h - pillH) * 0.5f
        val right = left + pillW
        val bottom = top + pillH
        val radius = pillH * 0.5f

        val strokeWidth = (1.6f * safeDensity * scale).coerceAtLeast(1f)
        val thumbInset = if (enabled) {
            (3.2f * safeDensity * scale).coerceAtLeast(2f)
        } else {
            (4.0f * safeDensity * scale).coerceAtLeast(2.5f)
        }
        val thumbRadius = (radius - thumbInset).coerceAtLeast(2f)
        val thumbCenterY = top + radius
        val thumbCenterX = if (enabled) {
            right - radius
        } else {
            left + radius
        }

        return EinkSwitchGeometry(
            trackLeft = left,
            trackTop = top,
            trackRight = right,
            trackBottom = bottom,
            cornerRadius = radius,
            strokeWidth = strokeWidth,
            thumbCenterX = thumbCenterX,
            thumbCenterY = thumbCenterY,
            thumbRadius = thumbRadius,
        )
    }
}
