package com.example

import com.example.theme.ChromaThemeManager

/**
 * Customization Studio entry Activity (ACTION_MAIN + CATEGORY_LAUNCHER).
 * Preserves the exact Web App Preview interface, applies all supported theme
 * settings via ChromaThemeManager, and stays visible after Apply so the user
 * can inspect the real application result, restore previous themes, or return
 * to the active Android Home Screen on demand.
 */
class MainActivity : BaseChromaWebActivity() {

    override val activityRole: String = "customization"

    public override fun onThemeAppliedByBridge(outcome: ChromaThemeManager.ThemeApplyOutcome) {
        // Keep Studio open so #applyOutcomeStatusStrip displays the real Android 13 /
        // WallpaperManager outcome and previous-theme controls remain accessible.
    }

    fun finishCustomizationAndReturnHome() {
        if (isFinishing || isDestroyed) return
        navigateToAndroidHomeScreen()
        finish()
    }

    override fun handleRootBackPressed() {
        finish()
    }
}
