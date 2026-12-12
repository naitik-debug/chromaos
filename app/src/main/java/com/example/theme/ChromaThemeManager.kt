package com.example.theme

import android.content.Context
import android.graphics.Color
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.example.data.WallpaperHelper
import com.example.data.WallpaperTarget
import com.example.model.ChromaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class ChromaThemeManager(private val context: Context) {

    internal val appContext: Context = context.applicationContext ?: context
    private val dataStore: DataStore<Preferences> = getOrCreateDataStore(appContext)
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wallpaperHelper = WallpaperHelper(appContext)
    val permissionManager = ThemePermissionManager(appContext)

    private val _themeFlow = MutableStateFlow(loadPersistedTheme())
    val themeFlow: StateFlow<ChromaTheme> = _themeFlow.asStateFlow()

    init {
        persistenceScope.launch {
            dataStore.data
                .catch { ex ->
                    if (ex is IOException) emit(emptyPreferences()) else throw ex
                }
                .collect { prefs ->
                    val raw = prefs[KEY_SAVED_STATE_PREF]
                    if (!raw.isNullOrBlank()) {
                        val parsed = ChromaTheme.fromJson(raw).validated()
                        if (parsed != _themeFlow.value) {
                            _themeFlow.value = parsed
                        }
                    }
                }
        }
    }

    data class ThemeApplyOutcome(
        val success: Boolean,
        val persistenceVerified: Boolean,
        val wallpaperApplied: Boolean,
        val homeWallpaperApplied: Boolean,
        val lockWallpaperApplied: Boolean,
        val wallpaperMessage: String,
        val hasPreviousTheme: Boolean,
        val theme: ChromaTheme,
        val appliedFeatures: List<String>,
        val restrictedFeatures: List<String>
    ) {
        val summaryMessage: String
            get() = buildSummary()

        fun toJsonString(): String {
            return JSONObject().apply {
                put("success", success)
                put("persistenceVerified", persistenceVerified)
                put("wallpaperApplied", wallpaperApplied)
                put("homeWallpaperApplied", homeWallpaperApplied)
                put("lockWallpaperApplied", lockWallpaperApplied)
                put("wallpaperMessage", wallpaperMessage)
                put("hasPreviousTheme", hasPreviousTheme)
                put("theme", theme.toJson())
                put("appliedFeatures", JSONArray(appliedFeatures))
                put("restrictedFeatures", JSONArray(restrictedFeatures))
                put("summaryMessage", summaryMessage)
            }.toString()
        }

        private fun buildSummary(): String {
            if (!persistenceVerified) {
                return "Failed to save theme configuration in DataStore"
            }
            return when {
                wallpaperApplied -> "Applied \"${theme.themeName}\" across ChromaOS & ${wallpaperMessage.replaceFirstChar { it.lowercase() }}"
                wallpaperMessage == "Wallpaper kept unchanged" -> "Applied \"${theme.themeName}\" across ChromaOS"
                else -> "Saved UI theme for \"${theme.themeName}\", but wallpaper not applied ($wallpaperMessage)"
            }
        }
    }

    fun getCurrentTheme(): ChromaTheme = _themeFlow.value

    fun getRawThemeJson(): String {
        val stored = readKeyFromDataStoreBlocking(KEY_SAVED_STATE_PREF)
        return if (!stored.isNullOrBlank()) stored else _themeFlow.value.toJson().toString()
    }

    fun hasPreviousTheme(): Boolean {
        return !readKeyFromDataStoreBlocking(KEY_PREVIOUS_STATE_PREF).isNullOrBlank()
    }

    fun getPreviousTheme(): ChromaTheme? {
        val prevRaw = readKeyFromDataStoreBlocking(KEY_PREVIOUS_STATE_PREF) ?: return null
        if (prevRaw.isBlank()) return null
        return ChromaTheme.fromJson(prevRaw).validated()
    }

    fun saveThemeDraft(rawJson: String): ChromaTheme {
        val validated = ChromaTheme.fromJson(rawJson).validated()
        _themeFlow.value = validated
        persistThemeBlocking(validated)
        return validated
    }

    fun saveLauncherLayout(rawLayoutJson: String): ChromaTheme {
        val incoming = ChromaTheme.fromJson(rawLayoutJson)
        val current = _themeFlow.value
        val merged = current.copy(
            homePinnedPackages = incoming.homePinnedPackages,
            dockPinnedPackages = incoming.dockPinnedPackages,
            appVisibility = incoming.appVisibility,
            customComponents = incoming.customComponents,
            showWeatherPill = incoming.showWeatherPill,
            showBatteryPill = incoming.showBatteryPill,
            showAppLabels = incoming.showAppLabels,
            showLockStatusText = incoming.showLockStatusText,
            updatedAtEpochMs = System.currentTimeMillis()
        ).validated()
        _themeFlow.value = merged
        persistThemeBlocking(merged)
        return merged
    }

    suspend fun applyTheme(
        rawJson: String,
        applyWallpaper: Boolean = true,
        widthPx: Int = 1080,
        heightPx: Int = 1920
    ): ThemeApplyOutcome {
        val currentApplied = _themeFlow.value
        val validated = ChromaTheme.fromJson(rawJson)
            .copy(updatedAtEpochMs = System.currentTimeMillis())
            .validated()

        val shouldSnapshotPrevious = hasMeaningfulVisualChange(currentApplied, validated)
        val persistedOk = persistAppliedWithPreviousSuspend(
            nextTheme = validated,
            previousTheme = if (shouldSnapshotPrevious) currentApplied else null
        )
        _themeFlow.value = validated

        return buildAndExecuteApplyOutcome(
            validated = validated,
            persistedOk = persistedOk,
            applyWallpaper = applyWallpaper,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }

    suspend fun restorePreviousTheme(
        applyWallpaper: Boolean = true,
        widthPx: Int = 1080,
        heightPx: Int = 1920
    ): ThemeApplyOutcome {
        val prevRaw = readKeyFromDataStoreSuspend(KEY_PREVIOUS_STATE_PREF)
        val currentApplied = _themeFlow.value
        if (prevRaw.isNullOrBlank()) {
            return ThemeApplyOutcome(
                success = false,
                persistenceVerified = true,
                wallpaperApplied = false,
                homeWallpaperApplied = false,
                lockWallpaperApplied = false,
                wallpaperMessage = "Wallpaper kept unchanged",
                hasPreviousTheme = false,
                theme = currentApplied,
                appliedFeatures = emptyList(),
                restrictedFeatures = listOf("No previous theme snapshot stored yet; apply a second theme first or use Reset Theme.")
            )
        }

        val previousTheme = ChromaTheme.fromJson(prevRaw)
            .copy(updatedAtEpochMs = System.currentTimeMillis())
            .validated()
        val persistedOk = persistAppliedWithPreviousSuspend(
            nextTheme = previousTheme,
            previousTheme = currentApplied
        )
        _themeFlow.value = previousTheme

        return buildAndExecuteApplyOutcome(
            validated = previousTheme,
            persistedOk = persistedOk,
            applyWallpaper = applyWallpaper,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }

    fun resetToDefault(): ChromaTheme {
        val currentApplied = _themeFlow.value
        val defaultTheme = ChromaTheme().validated()
        runBlocking(Dispatchers.IO) {
            persistAppliedWithPreviousSuspend(
                nextTheme = defaultTheme,
                previousTheme = if (currentApplied.themeId != defaultTheme.themeId) currentApplied else null
            )
        }
        _themeFlow.value = defaultTheme
        return defaultTheme
    }

    suspend fun resetToDefaultAndApply(
        applyWallpaper: Boolean = true,
        widthPx: Int = 1080,
        heightPx: Int = 1920
    ): ThemeApplyOutcome {
        val currentApplied = _themeFlow.value
        val defaultTheme = ChromaTheme().validated()
        val shouldSnapshotPrevious = hasMeaningfulVisualChange(currentApplied, defaultTheme)
        val persistedOk = persistAppliedWithPreviousSuspend(
            nextTheme = defaultTheme,
            previousTheme = if (shouldSnapshotPrevious) currentApplied else null
        )
        _themeFlow.value = defaultTheme

        return buildAndExecuteApplyOutcome(
            validated = defaultTheme,
            persistedOk = persistedOk,
            applyWallpaper = applyWallpaper,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }

    private suspend fun buildAndExecuteApplyOutcome(
        validated: ChromaTheme,
        persistedOk: Boolean,
        applyWallpaper: Boolean,
        widthPx: Int,
        heightPx: Int
    ): ThemeApplyOutcome {
        val appliedFeatures = if (persistedOk) {
            mutableListOf(
                "DataStore theme config (${validated.themeName})",
                "Color palette tokens (${validated.paletteColors.take(3).joinToString(", ")})",
                "Font pack (${validated.fontPack})",
                "Home Screen icons (${validated.iconStyle}, ${validated.iconSize}px, ${validated.homeGridColumns} cols)",
                "Dock (${validated.dockStyle}, ${validated.dockCornerRadius}dp)",
                "App Drawer (${validated.drawerBackgroundMode}, ${validated.drawerColumns} cols, ${validated.drawerSortOrder})",
                "Control Panel (${validated.controlPanelStyle}, ${validated.controlSurfaceMode})",
                "Lock Screen preview (${validated.lockDateStyle}, ${validated.lockTextColorMode})"
            )
        } else {
            mutableListOf()
        }

        val capabilities = permissionManager.inspectCapabilities()
        val restrictedFeatures = capabilities.oemLimitations.toMutableList()
        if (!persistedOk) {
            restrictedFeatures.add(0, "DataStore write/read-back verification failed when saving theme")
        }

        var wallpaperApplied = false
        var homeApplied = false
        var lockApplied = false
        var wallpaperMsg = "Wallpaper kept unchanged"

        if (applyWallpaper) {
            val target = WallpaperTarget.fromString(validated.wallpaperTarget)
            if (validated.wallpaperMode == "custom") {
                val customRes = wallpaperHelper.applySavedCustomWallpaper(
                    whichScreen = target,
                    fallbackDataUri = validated.customWallpaperDataUrl
                )
                wallpaperApplied = customRes.success
                homeApplied = customRes.homeApplied
                lockApplied = customRes.lockApplied
                wallpaperMsg = customRes.message
                if (customRes.success) {
                    appliedFeatures.add("Custom photo wallpaper (${validated.wallpaperTarget})")
                }
                if (customRes.restrictionReason.isNotBlank()) {
                    restrictedFeatures.add(0, customRes.restrictionReason)
                }
            } else {
                val colorInts = validated.paletteColors.map { hex ->
                    runCatching { Color.parseColor(hex) }.getOrDefault(Color.parseColor("#291C0E"))
                }
                val res = wallpaperHelper.applyThemeWallpaperDetailed(
                    colors = colorInts,
                    wallpaperMode = validated.wallpaperMode,
                    whichScreen = target,
                    width = widthPx.coerceAtLeast(720),
                    height = heightPx.coerceAtLeast(1280)
                )
                wallpaperApplied = res.success
                homeApplied = res.homeApplied
                lockApplied = res.lockApplied
                wallpaperMsg = res.message
                if (res.success) {
                    val label = when {
                        res.homeApplied && res.lockApplied -> "System wallpaper (Home & Lock)"
                        res.homeApplied -> "System wallpaper (Home Screen)"
                        else -> "System wallpaper (Lock Screen)"
                    }
                    appliedFeatures.add(label)
                }
                if (res.restrictionReason.isNotBlank()) {
                    restrictedFeatures.add(0, res.restrictionReason)
                }
            }
        }

        val hasPrev = hasPreviousTheme()
        val overallSuccess = persistedOk && (!applyWallpaper || wallpaperApplied)
        return ThemeApplyOutcome(
            success = overallSuccess,
            persistenceVerified = persistedOk,
            wallpaperApplied = wallpaperApplied,
            homeWallpaperApplied = homeApplied,
            lockWallpaperApplied = lockApplied,
            wallpaperMessage = wallpaperMsg,
            hasPreviousTheme = hasPrev,
            theme = validated,
            appliedFeatures = appliedFeatures,
            restrictedFeatures = restrictedFeatures
        )
    }

    private fun hasMeaningfulVisualChange(a: ChromaTheme, b: ChromaTheme): Boolean {
        return a.themeId != b.themeId ||
            a.osPreset != b.osPreset ||
            a.paletteColors != b.paletteColors ||
            a.fontPack != b.fontPack ||
            a.iconStyle != b.iconStyle ||
            a.iconShape != b.iconShape ||
            a.dockStyle != b.dockStyle ||
            a.drawerBackgroundMode != b.drawerBackgroundMode ||
            a.controlSurfaceMode != b.controlSurfaceMode ||
            a.controlPanelStyle != b.controlPanelStyle ||
            a.wallpaperMode != b.wallpaperMode ||
            a.customWallpaperDataUrl != b.customWallpaperDataUrl
    }

    private suspend fun readKeyFromDataStoreSuspend(key: Preferences.Key<String>): String? {
        return runCatching {
            dataStore.data
                .catch { ex ->
                    if (ex is IOException) emit(emptyPreferences()) else throw ex
                }
                .first()[key]
        }.getOrNull()
    }

    private fun readKeyFromDataStoreBlocking(key: Preferences.Key<String>): String? {
        return runBlocking(Dispatchers.IO) {
            readKeyFromDataStoreSuspend(key)
        }
    }

    private fun loadPersistedTheme(): ChromaTheme {
        val dataStoreJson = readKeyFromDataStoreBlocking(KEY_SAVED_STATE_PREF)
        if (!dataStoreJson.isNullOrBlank()) {
            return ChromaTheme.fromJson(dataStoreJson).validated()
        }

        // One-time migration from legacy SharedPreferences to DataStore (no duplicate stores)
        val legacyPrefs = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        val legacyJson = legacyPrefs.getString(LEGACY_KEY_SAVED_STATE, null)
        if (!legacyJson.isNullOrBlank()) {
            val migrated = ChromaTheme.fromJson(legacyJson).validated()
            if (persistThemeBlocking(migrated)) {
                legacyPrefs.edit().remove(LEGACY_KEY_SAVED_STATE).apply()
            }
            return migrated
        }

        return ChromaTheme().validated()
    }

    private suspend fun persistAppliedWithPreviousSuspend(
        nextTheme: ChromaTheme,
        previousTheme: ChromaTheme?
    ): Boolean {
        return runCatching {
            val serialized = nextTheme.toJson().toString()
            dataStore.edit { prefs ->
                if (previousTheme != null) {
                    prefs[KEY_PREVIOUS_STATE_PREF] = previousTheme.toJson().toString()
                }
                prefs[KEY_SAVED_STATE_PREF] = serialized
            }
            val verified = dataStore.data.first()[KEY_SAVED_STATE_PREF]
            verified == serialized
        }.getOrDefault(false)
    }

    private suspend fun persistThemeSuspend(theme: ChromaTheme): Boolean {
        return persistAppliedWithPreviousSuspend(theme, previousTheme = null)
    }

    private fun persistThemeBlocking(theme: ChromaTheme): Boolean {
        return runCatching {
            runBlocking(Dispatchers.IO) {
                persistThemeSuspend(theme)
            }
        }.getOrDefault(false)
    }

    companion object {
        const val DATASTORE_NAME = "chromaos_theme_store"
        const val LEGACY_PREFS_NAME = "chromaos_prefs"
        const val LEGACY_KEY_SAVED_STATE = "saved_state"
        private val KEY_SAVED_STATE_PREF = stringPreferencesKey("saved_theme_json")
        private val KEY_PREVIOUS_STATE_PREF = stringPreferencesKey("previous_theme_json")

        @Volatile
        private var sharedInstance: ChromaThemeManager? = null
        private val dataStoresByPath = ConcurrentHashMap<String, DataStore<Preferences>>()

        internal fun getOrCreateDataStore(appContext: Context): DataStore<Preferences> {
            val targetFile = appContext.preferencesDataStoreFile(DATASTORE_NAME)
            val key = targetFile.canonicalPath
            return dataStoresByPath[key] ?: synchronized(dataStoresByPath) {
                dataStoresByPath[key] ?: PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                    produceFile = { targetFile }
                ).also { dataStoresByPath[key] = it }
            }
        }

        fun getInstance(context: Context): ChromaThemeManager {
            val targetApp = context.applicationContext ?: context
            val existing = sharedInstance
            if (existing != null && existing.appContext === targetApp) {
                return existing
            }
            return synchronized(this) {
                val lockedExisting = sharedInstance
                if (lockedExisting != null && lockedExisting.appContext === targetApp) {
                    lockedExisting
                } else {
                    ChromaThemeManager(targetApp).also {
                        sharedInstance = it
                    }
                }
            }
        }
    }
}
