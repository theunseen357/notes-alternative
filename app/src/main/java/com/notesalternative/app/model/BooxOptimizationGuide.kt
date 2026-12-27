package com.notesalternative.app.model

/**
 * Pure structured data for the recommended Onyx Boox E-Ink Center ("App Optimization") settings
 * for Notes Alternative, presented once on first launch and re-openable anytime from Settings.
 */
object BooxOptimizationGuide {

    data class SettingItem(
        val label: String,
        val recommendedValue: String,
        val note: String? = null,
        val critical: Boolean = false,
    )

    data class TabSection(
        val tabName: String,
        val items: List<SettingItem>,
    )

    const val HOW_TO_OPEN_STEPS =
        "Swipe down from top-right \u2192 E-Ink Center \u2192 App Optimization \u2192 Customize"

    const val REFRESH_MODE_TIP =
        "Main Refresh Mode (one screen back): set to HD (Normal) — do NOT use Regal, Speed, or A2. E-Ink Center Regal forces a full-screen refresh on every Side Rail tap, whereas HD matches Boox Notes with instant partial UI updates."

    const val BACKGROUND_CALLOUT_TITLE =
        "Important: Stay Active in Background \u2192 Unlimited"

    const val BACKGROUND_CALLOUT_BODY =
        "Boox defaults to 5 min, which freezes the app in the background. Under Others, set Stay active in the background to Unlimited for instant resume, reliable saves, and QR export."

    val sections: List<TabSection> = listOf(
        TabSection(
            tabName = "Refresh",
            items = listOf(
                SettingItem(
                    label = "Main Refresh Mode (E-Ink Center)",
                    recommendedValue = "HD (Normal)",
                    note = "Matches Boox Notes: crisp 16-gray canvas with zero full-screen flash on Side Rail taps (avoid Regal, which overrides partial UI updates to full-screen).",
                    critical = true,
                ),
                SettingItem(
                    label = "Switch to Speed Mode when dragging",
                    recommendedValue = "OFF",
                    note = "The app manages fast A2 motion itself during pan, zoom, and lasso.",
                    critical = true,
                ),
                SettingItem(
                    label = "Full Refresh after Drag Page",
                    recommendedValue = "OFF",
                    note = "Prevents Boox from forcing a full-screen flash 1s after every drag.",
                    critical = true,
                ),
                SettingItem(
                    label = "Auto Full Refresh When Switching Pages",
                    recommendedValue = "OFF",
                ),
                SettingItem(
                    label = "Full Refresh by Tap",
                    recommendedValue = "0 / Off",
                    note = "Slide all the way left so Boox never flashes automatically every 20 taps.",
                    critical = true,
                ),
                SettingItem(
                    label = "Animation Filter Time",
                    recommendedValue = "0 ms",
                    note = "Removes 50 ms delay on Side Rail and partial E-Ink updates.",
                    critical = true,
                ),
            ),
        ),
        TabSection(
            tabName = "Color",
            items = listOf(
                SettingItem(
                    label = "Cover Color",
                    recommendedValue = "0",
                    note = "Keeps grays, PDFs, markers, and thumbnails accurate.",
                    critical = true,
                ),
                SettingItem(
                    label = "Background Color",
                    recommendedValue = "0",
                    note = "Prevents whitening out subtle grid lines and light highlighters.",
                    critical = true,
                ),
                SettingItem(
                    label = "Bold Webpage Font",
                    recommendedValue = "OFF",
                ),
                SettingItem(
                    label = "Icon Color / Webpage Font Color",
                    recommendedValue = "0",
                ),
                SettingItem(
                    label = "Webpage Font Size",
                    recommendedValue = "100",
                ),
            ),
        ),
        TabSection(
            tabName = "Display",
            items = listOf(
                SettingItem(
                    label = "Text Outline",
                    recommendedValue = "0",
                ),
                SettingItem(
                    label = "Bold Title, Menu and Main Text",
                    recommendedValue = "OFF",
                ),
                SettingItem(
                    label = "Eliminate Font Aliasing",
                    recommendedValue = "OFF",
                ),
            ),
        ),
        TabSection(
            tabName = "Others",
            items = listOf(
                SettingItem(
                    label = "Stay active in the background",
                    recommendedValue = "Unlimited",
                    note = "Boox defaults to 5 min — switch to Unlimited so the app is not frozen.",
                    critical = true,
                ),
                SettingItem(
                    label = "System Orientation Uniformity",
                    recommendedValue = "OFF",
                ),
                SettingItem(
                    label = "Scrolling Distance",
                    recommendedValue = "OFF",
                ),
                SettingItem(
                    label = "App Startup Acceleration",
                    recommendedValue = "OFF",
                ),
            ),
        ),
    )
}
