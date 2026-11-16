package com.example

import android.content.Intent

/**
 * Dedicated Android Home Launcher Activity (CATEGORY_HOME + CATEGORY_DEFAULT).
 * Runs in its own isolated launcher taskAffinity so closing MainActivity never
 * terminates Home or traps users inside the customization WebView.
 */
class HomeLauncherActivity : BaseChromaWebActivity() {

    override val activityRole: String = "launcher"

    override fun onResume() {
        super.onResume()
        evaluateJs("window.onHomeResume && window.onHomeResume();")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        refreshInstalledAppsCacheAsync(notifyWeb = true)
    }

    override fun handleRootBackPressed() {
        // Android Home launchers remain at Home when Back is pressed at the root desktop.
    }
}
