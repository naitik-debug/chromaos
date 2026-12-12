package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.WindowManager
import com.example.data.WallpaperTarget
import com.example.model.ChromaTheme
import com.example.theme.ChromaThemeManager
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("ChromaOS", appName)
    }

    @Test
    fun `verify WallpaperTarget parsing`() {
        assertEquals(WallpaperTarget.HOME, WallpaperTarget.fromString("home"))
        assertEquals(WallpaperTarget.HOME, WallpaperTarget.fromString(" HOME "))
        assertEquals(WallpaperTarget.LOCK, WallpaperTarget.fromString("lock"))
        assertEquals(WallpaperTarget.BOTH, WallpaperTarget.fromString("both"))
        assertEquals(WallpaperTarget.BOTH, WallpaperTarget.fromString(null))
    }

    @Test
    fun `verify offline web assets fonts and phosphor icons exist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rootAssets = context.assets.list("chromaos")?.toList() ?: emptyList()
        assertTrue("index.html should exist", rootAssets.contains("index.html"))
        assertTrue("tailwind.cdn.js should exist", rootAssets.contains("tailwind.cdn.js"))
        assertTrue("recharts.min.js should exist", rootAssets.contains("recharts.min.js"))
        assertTrue("react.production.min.js should exist", rootAssets.contains("react.production.min.js"))
        assertTrue("react-dom.production.min.js should exist", rootAssets.contains("react-dom.production.min.js"))

        val fontAssets = context.assets.list("chromaos/fonts")?.toList() ?: emptyList()
        listOf(
            "syne.ttf",
            "cormorant_garamond.ttf",
            "plus_jakarta_sans.ttf",
            "space_grotesk.ttf",
            "jetbrains_mono.ttf",
            "outfit.ttf"
        ).forEach { fontFile ->
            assertTrue("Font asset $fontFile should exist", fontAssets.contains(fontFile))
        }

        val phosphorStyles = context.assets.list("chromaos/phosphor/regular")?.toList() ?: emptyList()
        assertTrue("Phosphor regular style.css should exist", phosphorStyles.contains("style.css"))
    }

    @Test
    fun `verify manifest HOME launcher filter and policy compliant permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertFalse("Must not request READ_EXTERNAL_STORAGE", permissions.contains(android.Manifest.permission.READ_EXTERNAL_STORAGE))
        assertFalse("Must not request READ_MEDIA_IMAGES", permissions.contains("android.permission.READ_MEDIA_IMAGES"))
        assertFalse("Must not declare QUERY_ALL_PACKAGES", permissions.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertTrue("Should declare SET_WALLPAPER", permissions.contains(android.Manifest.permission.SET_WALLPAPER))

        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            `package` = context.packageName
        }
        val resolvedHome = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue(
            "HomeLauncherActivity must handle CATEGORY_HOME",
            resolvedHome.any { it.activityInfo.name == HomeLauncherActivity::class.java.name }
        )
        assertFalse(
            "MainActivity must NOT register CATEGORY_HOME filter",
            resolvedHome.any { it.activityInfo.name == MainActivity::class.java.name }
        )

        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            `package` = context.packageName
        }
        val resolvedLauncher = pm.queryIntentActivities(launcherIntent, 0)
        assertTrue(
            "MainActivity must handle CATEGORY_LAUNCHER",
            resolvedLauncher.any { it.activityInfo.name == MainActivity::class.java.name }
        )
        assertFalse(
            "HomeLauncherActivity must NOT appear as a separate app icon in CATEGORY_LAUNCHER",
            resolvedLauncher.any { it.activityInfo.name == HomeLauncherActivity::class.java.name }
        )
    }

    @Test
    fun `verify ChromaTheme validation clamping and roundtrip JSON serialization`() {
        val inputJson = JSONObject().apply {
            put("themeId", "abyssal-lagoon")
            put("themeName", "Abyssal Lagoon")
            put("osPreset", "nothing")
            put("colors", JSONArray(listOf("#05161A", "#072e33", "#0c7075", "#abc", "#6DA5C0")))
            put("fontPack", "ndot")
            put("iconStyle", "monochrome")
            put("iconShape", "50%")
            put("iconSize", 99) // clamped to 64
            put("homeGridColumns", 8) // clamped to 5
            put("dockStyle", "floating")
            put("dockOpacity", 0.01) // clamped to 0.15
            put("dockCornerRadius", 99) // clamped to 36
            put("drawerBackgroundMode", "oled")
            put("drawerColumns", 1) // clamped to 3
            put("drawerSortOrder", "za")
            put("drawerSearchStyle", "minimal")
            put("controlSurfaceMode", "high-contrast")
            put("controlButtonShape", "sharp")
            put("controlCornerRadius", 2) // clamped to 8
            put("controlTransparency", 1.5) // clamped to 0.98
            put("controlIconAppearance", "outlined")
            put("lockDateStyle", "numeric")
            put("lockTextColorMode", "custom")
            put("lockCustomTextColor", "#f0a")
            put("lockBackdropDim", 0.99) // clamped to 0.75
            put("homePinnedPackages", JSONArray(listOf("com.android.dialer", "com.android.dialer", "", "com.android.settings")))
            put("dockPinnedPackages", JSONArray(listOf("com.android.chrome", "com.android.chrome", "a", "b", "c", "d", "e")))
        }.toString()

        val parsed = ChromaTheme.fromJson(inputJson)
        assertEquals("abyssal-lagoon", parsed.themeId)
        assertEquals("nothing", parsed.osPreset)
        assertEquals("#AABBCC", parsed.paletteColors[3])
        assertEquals("ndot", parsed.fontPack)
        assertEquals("monochrome", parsed.iconStyle)
        assertEquals(64, parsed.iconSize)
        assertEquals(5, parsed.homeGridColumns)
        assertEquals("floating", parsed.dockStyle)
        assertEquals(0.15f, parsed.dockOpacity, 0.001f)
        assertEquals(36, parsed.dockCornerRadius)
        assertEquals("oled", parsed.drawerBackgroundMode)
        assertEquals(3, parsed.drawerColumns)
        assertEquals("za", parsed.drawerSortOrder)
        assertEquals("minimal", parsed.drawerSearchStyle)
        assertEquals("high-contrast", parsed.controlSurfaceMode)
        assertEquals("sharp", parsed.controlButtonShape)
        assertEquals(8, parsed.controlCornerRadius)
        assertEquals(0.98f, parsed.controlTransparency, 0.001f)
        assertEquals("outlined", parsed.controlIconAppearance)
        assertEquals("numeric", parsed.lockDateStyle)
        assertEquals("custom", parsed.lockTextColorMode)
        assertEquals("#FF00AA", parsed.lockCustomTextColor)
        assertEquals(0.75f, parsed.lockBackdropDim, 0.001f)
        assertEquals(listOf("com.android.dialer", "com.android.settings"), parsed.homePinnedPackages)
        assertEquals(listOf("com.android.chrome", "a", "b", "c", "d"), parsed.dockPinnedPackages)

        val reparsed = ChromaTheme.fromJson(parsed.toJson().toString())
        assertEquals(parsed.themeName, reparsed.themeName)
        assertEquals(parsed.iconStyle, reparsed.iconStyle)
        assertEquals(parsed.drawerBackgroundMode, reparsed.drawerBackgroundMode)
        assertEquals(parsed.controlSurfaceMode, reparsed.controlSurfaceMode)
        assertEquals(parsed.lockDateStyle, reparsed.lockDateStyle)
        assertEquals(parsed.homePinnedPackages, reparsed.homePinnedPackages)
        assertEquals(parsed.dockPinnedPackages, reparsed.dockPinnedPackages)
        val lightTheme = ChromaTheme.fromJson(
            JSONObject().apply { put("controlSurfaceMode", "light-glass") }.toString()
        )
        assertEquals("light-glass", lightTheme.controlSurfaceMode)

        val lightCardTheme = ChromaTheme.fromJson(
            JSONObject().apply { put("controlSurfaceMode", "light-card") }.toString()
        )
        assertEquals("light-card", lightCardTheme.controlSurfaceMode)
    }

    @Test
    fun `verify ChromaThemeManager persists switches resets and returns honest apply outcome`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager1 = ChromaThemeManager.getInstance(context)
        manager1.resetToDefault()

        val customJson = JSONObject().apply {
            put("themeId", "matcha-botanical")
            put("themeName", "Matcha Botanical")
            put("osPreset", "pixel")
            put("fontPack", "space")
            put("iconStyle", "outlined")
            put("homeGridColumns", 5)
            put("dockStyle", "tinted")
            put("drawerBackgroundMode", "light")
            put("drawerColumns", 5)
            put("drawerSortOrder", "system")
            put("controlSurfaceMode", "light-glass")
            put("controlButtonShape", "squircle")
            put("lockDateStyle", "long")
            put("wallpaperMode", "botanical")
        }.toString()

        val outcome = manager1.applyTheme(customJson, applyWallpaper = false)
        assertTrue(outcome.success)
        assertTrue(outcome.persistenceVerified)
        assertEquals("Matcha Botanical", outcome.theme.themeName)
        assertEquals("Matcha Botanical", manager1.themeFlow.value.themeName)
        assertTrue(outcome.appliedFeatures.any { it.contains("outlined") })
        assertTrue(outcome.appliedFeatures.any { it.contains("light") })
        assertTrue(outcome.appliedFeatures.any { it.contains("light-glass") })
        assertTrue(outcome.restrictedFeatures.any { it.contains("Keyguard") })

        // Verify missing custom wallpaper is reported honestly rather than faking success
        val missingCustomJson = JSONObject().apply {
            put("themeId", "custom-missing-wp")
            put("themeName", "Incomplete Custom")
            put("wallpaperMode", "custom")
            put("customWallpaperDataUrl", "")
        }.toString()
        val failedWpOutcome = manager1.applyTheme(missingCustomJson, applyWallpaper = true)
        assertTrue(failedWpOutcome.persistenceVerified)
        assertFalse("Missing custom image must not claim wallpaperApplied=true", failedWpOutcome.wallpaperApplied)
        assertFalse("Incomplete wallpaper apply must not report overall success=true", failedWpOutcome.success)
        assertTrue(failedWpOutcome.summaryMessage.contains("not applied", ignoreCase = true))

        // Verify persistence across a new ChromaThemeManager instance
        val manager2 = ChromaThemeManager(context)
        val restored = manager2.getCurrentTheme()
        assertEquals("custom-missing-wp", restored.themeId)

        val restoredMatcha = ChromaTheme.fromJson(customJson).validated()
        manager2.saveThemeDraft(restoredMatcha.toJson().toString())
        val manager3 = ChromaThemeManager(context)
        val synced = manager3.getCurrentTheme()
        assertEquals("matcha-botanical", synced.themeId)
        assertEquals("space", synced.fontPack)
        assertEquals("outlined", synced.iconStyle)
        assertEquals("light", synced.drawerBackgroundMode)
        assertEquals("light-glass", synced.controlSurfaceMode)
        assertEquals("long", synced.lockDateStyle)

        val reset = manager3.resetToDefault()
        assertNotEquals("matcha-botanical", reset.themeId)
        assertEquals("espresso-roast", reset.themeId)
    }

    @Test
    fun `verify separated MainActivity customization and HomeLauncherActivity launcher lifecycle`() {
        val mainController = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val mainActivity = mainController.get()
        val mainBridge = mainActivity.ChromaAndroidBridge(mainActivity)

        assertEquals("customization", mainBridge.getActivityRole())
        assertFalse("MainActivity must not report isLaunchedAsHome=true", mainBridge.isLaunchedAsHome())

        val sysInfo = JSONObject(mainBridge.getSystemInfo())
        assertEquals("ChromaOS", sysInfo.getString("appName"))
        assertEquals("customization", sysInfo.getString("activityRole"))
        assertEquals("datastore", sysInfo.getString("themeStorage"))
        assertEquals(BuildConfig.VERSION_NAME, sysInfo.getString("versionName"))
        assertEquals(BuildConfig.VERSION_CODE, sysInfo.getInt("versionCode"))

        val mainWallpaperFlagSet =
            (mainActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0
        assertFalse("Customization MainActivity must NOT show system wallpaper overlay", mainWallpaperFlagSet)

        val draftPayload = JSONObject().apply {
            put("themeId", "nordic-fjord")
            put("themeName", "Nordic Fjord")
            put("activeOs", "ios")
            put("iconStyle", "nothing")
            put("drawerBackgroundMode", "oled")
            put("controlSurfaceMode", "light-glass")
            put("controlButtonShape", "rounded")
        }.toString()

        val savedDraft = JSONObject(mainBridge.saveThemeDraft(draftPayload))
        assertEquals("Nordic Fjord", savedDraft.getString("themeName"))
        assertEquals("nothing", savedDraft.getString("iconStyle"))

        val currentTheme = JSONObject(mainBridge.getCurrentTheme())
        assertEquals("nordic-fjord", currentTheme.getString("themeId"))
        assertEquals("oled", currentTheme.getString("drawerBackgroundMode"))
        assertEquals("light-glass", currentTheme.getString("controlSurfaceMode"))
        assertEquals("rounded", currentTheme.getString("controlButtonShape"))

        val homeController = Robolectric.buildActivity(
            HomeLauncherActivity::class.java,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ).create().start().resume()
        val homeActivity = homeController.get()
        val homeBridge = homeActivity.ChromaAndroidBridge(homeActivity)

        assertEquals("launcher", homeBridge.getActivityRole())
        assertTrue("HomeLauncherActivity must report isLaunchedAsHome=true", homeBridge.isLaunchedAsHome())
        val homeWallpaperFlagSet =
            (homeActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0
        assertTrue("HomeLauncherActivity must enable FLAG_SHOW_WALLPAPER", homeWallpaperFlagSet)

        // Shared singleton DataStore-backed ChromaThemeManager keeps HomeLauncherActivity synchronized
        assertEquals("nordic-fjord", JSONObject(homeBridge.getCurrentTheme()).getString("themeId"))

        // App Drawer list must never include HomeLauncherActivity itself
        val appsJsonArr = JSONArray(homeActivity.buildInstalledAppsJsonSync())
        val listedClasses = (0 until appsJsonArr.length()).map { appsJsonArr.getJSONObject(it).optString("activityName") }
        assertFalse("HomeLauncherActivity must not appear as an app in drawer", listedClasses.contains(HomeLauncherActivity::class.java.name))

        // Root Back press on HomeLauncherActivity must NOT finish Home
        homeActivity.onBackPressedDispatcher.onBackPressed()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse("HomeLauncherActivity must stay alive on root Back", homeActivity.isFinishing)

        val batteryPayload = JSONObject(homeBridge.getBatteryInfo())
        assertTrue(batteryPayload.has("phone"))
        assertTrue(batteryPayload.has("connectedDevices"))
        assertTrue(batteryPayload.has("hasBtPermission"))

        val hardwarePayload = JSONObject(homeBridge.getHardwareState())
        assertTrue(hardwarePayload.has("volume"))
        assertTrue(hardwarePayload.has("brightness"))
        assertTrue(hardwarePayload.has("isDefaultLauncher"))
        assertEquals("launcher", hardwarePayload.getString("activityRole"))
        assertEquals(BuildConfig.VERSION_NAME, hardwarePayload.getString("versionName"))

        val launchMissing = JSONObject(homeBridge.launchApp("com.nonexistent.fake.pkg"))
        assertFalse(launchMissing.getBoolean("success"))
        assertTrue(launchMissing.getString("error").isNotBlank())

        val launchBadComp = JSONObject(homeBridge.launchComponent("com.nonexistent.fake.pkg", "com.nonexistent.fake.MainActivity"))
        assertFalse(launchBadComp.getBoolean("success"))
        assertTrue(launchBadComp.getString("error").isNotBlank())

        val flashResult = JSONObject(homeBridge.toggleFlashlight(true))
        assertTrue(flashResult.has("success"))
        assertTrue(flashResult.has("enabled"))
        assertTrue(flashResult.has("error"))

        // Applying theme on MainActivity keeps MainActivity open so result UI stays visible
        val sampleOutcome = ChromaThemeManager.ThemeApplyOutcome(
            success = true,
            persistenceVerified = true,
            wallpaperApplied = true,
            homeWallpaperApplied = true,
            lockWallpaperApplied = true,
            wallpaperMessage = "System wallpaper updated (Home & Lock)",
            hasPreviousTheme = true,
            theme = ChromaTheme.fromJson(draftPayload).validated(),
            appliedFeatures = listOf("ChromaOS palette"),
            restrictedFeatures = listOf("OEM status bar")
        )
        mainActivity.onThemeAppliedByBridge(sampleOutcome)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse("MainActivity must stay open after Apply so user sees actual outcome", mainActivity.isFinishing)

        val diagJson = JSONObject(homeBridge.getPermissionDiagnostics())
        assertTrue(diagJson.has("isWallpaperSupported"))
        assertTrue(diagJson.has("isSetWallpaperAllowed"))
        assertTrue(diagJson.getJSONArray("oemLimitations").length() >= 3)

        // Reset and explicit finishCustomizationAndReturnHome still returns to CATEGORY_HOME cleanly
        val resetTheme = JSONObject(mainBridge.resetThemeToDefault())
        assertEquals("espresso-roast", resetTheme.getString("themeId"))
        mainActivity.finishCustomizationAndReturnHome()
        assertTrue("MainActivity must finish after closing customization", mainActivity.isFinishing)
        assertFalse("Finishing MainActivity must NOT finish HomeLauncherActivity", homeActivity.isFinishing)

        val nextStartedIntent = org.robolectric.Shadows.shadowOf(mainActivity).nextStartedActivity
        assertTrue(
            "Closing customization must navigate to Android CATEGORY_HOME",
            nextStartedIntent != null && nextStartedIntent.hasCategory(Intent.CATEGORY_HOME)
        )

        homeController.destroy()
        mainController.destroy()
    }

    @Test
    fun `verify previous theme snapshot restore resetToDefaultAndApply and layout-only save`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ChromaThemeManager.getInstance(context)
        manager.resetToDefault()

        // Apply Theme A (matcha-botanical)
        val themeAJson = JSONObject().apply {
            put("themeId", "matcha-botanical")
            put("themeName", "Matcha Botanical")
            put("fontPack", "space")
            put("iconStyle", "outlined")
        }.toString()
        val outcomeA = manager.applyTheme(themeAJson, applyWallpaper = false)
        assertTrue(outcomeA.success)
        assertTrue("Applying Matcha over default should record previous snapshot", manager.hasPreviousTheme())
        assertEquals("espresso-roast", manager.getPreviousTheme()?.themeId)

        // Apply Theme B (abyssal-lagoon)
        val themeBJson = JSONObject().apply {
            put("themeId", "abyssal-lagoon")
            put("themeName", "Abyssal Lagoon")
            put("fontPack", "ndot")
            put("controlSurfaceMode", "high-contrast")
        }.toString()
        val outcomeB = manager.applyTheme(themeBJson, applyWallpaper = false)
        assertTrue(outcomeB.success)
        assertTrue(outcomeB.hasPreviousTheme)
        assertEquals("matcha-botanical", manager.getPreviousTheme()?.themeId)

        // Saving desktop layout/pins only must NOT alter active theme identity, font, or palette
        val layoutOnlyJson = JSONObject().apply {
            put("themeId", "unapplied-preview-id")
            put("themeName", "Unapplied Preview")
            put("fontPack", "syne")
            put("homePinnedPackages", JSONArray(listOf("com.android.settings", "com.android.dialer")))
            put("dockPinnedPackages", JSONArray(listOf("com.android.chrome")))
        }.toString()
        val afterLayout = manager.saveLauncherLayout(layoutOnlyJson)
        assertEquals("abyssal-lagoon", afterLayout.themeId)
        assertEquals("ndot", afterLayout.fontPack)
        assertEquals(listOf("com.android.settings", "com.android.dialer"), afterLayout.homePinnedPackages)
        assertEquals(listOf("com.android.chrome"), afterLayout.dockPinnedPackages)

        // Restore previous returns to Matcha Botanical
        val restoredOutcome = manager.restorePreviousTheme(applyWallpaper = false)
        assertTrue(restoredOutcome.success)
        assertEquals("matcha-botanical", restoredOutcome.theme.themeId)
        assertEquals("Matcha Botanical", manager.getCurrentTheme().themeName)

        // Reset to default and verify previous snapshot still holds Matcha Botanical
        val resetOutcome = manager.resetToDefaultAndApply(applyWallpaper = false)
        assertTrue(resetOutcome.persistenceVerified)
        assertEquals("espresso-roast", resetOutcome.theme.themeId)
        assertEquals("matcha-botanical", manager.getPreviousTheme()?.themeId)
    }
}
