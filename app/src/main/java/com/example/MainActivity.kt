package com.example

import com.example.theme.ChromaThemeManager

/**
 * Customization Studio entry Activity (ACTION_MAIN + CATEGORY_LAUNCHER).
 * Preserves the exact Web App Preview interface, applies all supported theme
 * settings via ChromaThemeManager, closes ONLY this customization Activity
 * cleanly after applying, and returns to the active Android Home Screen.
 */
class MainActivity : BaseChromaWebActivity() {

    override val activityRole: String = "customization"

    override fun onThemeAppliedByBridge(outcome: ChromaThemeManager.ThemeApplyOutcome) {
        if (!outcome.persistenceVerified) return
        mainHandler.postDelayed({
            finishCustomizationAndReturnHome()
        }, APPLY_CLOSE_DELAY_MS)
    }

    fun finishCustomizationAndReturnHome() {
        if (isFinishing || isDestroyed) return
        navigateToAndroidHomeScreen()
        finish()
    }

    override fun handleRootBackPressed() {
        finish()
    }

    companion object {
        const val APPLY_CLOSE_DELAY_MS = 450L
    }
}
