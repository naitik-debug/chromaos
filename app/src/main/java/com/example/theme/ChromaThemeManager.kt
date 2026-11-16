package com.example.theme

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Color
import android.provider.Settings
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
        val wallpaperMessage: String,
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
                put("wallpaperMessage", wallpaperMessage)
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
        val stored = readRawThemeFromDataStoreBlocking()
        return if (!stored.isNullOrBlank()) stored else _themeFlow.value.toJson().toString()
    }

    fun saveThemeDraft(rawJson: String): ChromaTheme {
        val validated = ChromaTheme.fromJson(rawJson).validated()
        _themeFlow.value = validated
        persistThemeBlocking(validated)
        return validated
    }

    suspend fun applyTheme(
        rawJson: String,
        applyWallpaper: Boolean = true,
        widthPx: Int = 1080,
        heightPx: Int = 1920
    ): ThemeApplyOutcome {
        val validated = ChromaTheme.fromJson(rawJson)
            .copy(updatedAtEpochMs = System.currentTimeMillis())
            .validated()

        val persistedOk = persistThemeSuspend(validated)
        _themeFlow.value = validated

        val appliedFeatures = if (persistedOk) {
            mutableListOf(
                "DataStore theme config (${validated.themeName})",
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

        val restrictedFeatures = mutableListOf(
            "System notification icons & third-party app launcher icons outside ChromaOS remain controlled by Android",
            "System status bar, navigation bar, and secure Keyguard authentication cannot be replaced by a standard launcher"
        )
        if (!persistedOk) {
            restrictedFeatures.add(0, "DataStore write/read-back verification failed when saving theme")
        }

        if (!Settings.System.canWrite(appContext)) {
            restrictedFeatures.add("System-wide brightness requires 'Modify system settings' access (window brightness fallback active)")
        }

        var wallpaperApplied = false
        var wallpaperMsg = "Wallpaper kept unchanged"

        if (applyWallpaper) {
            if (validated.wallpaperMode == "custom") {
                if (validated.customWallpaperDataUrl.isNotBlank()) {
                    wallpaperApplied = true
                    wallpaperMsg = "Custom wallpaper preserved"
                    appliedFeatures.add("Custom wallpaper (${validated.wallpaperTarget})")
                } else {
                    wallpaperApplied = false
                    wallpaperMsg = "No custom wallpaper image selected"
                    restrictedFeatures.add("Custom wallpaper selected without an image; pick a photo first")
                }
            } else {
                val wm = runCatching { WallpaperManager.getInstance(appContext) }.getOrNull()
                if (wm == null || !wm.isWallpaperSupported) {
                    wallpaperMsg = "WallpaperManager unavailable on this profile"
                    restrictedFeatures.add("System wallpaper setting unsupported on this device profile")
                } else {
                    val colorInts = validated.paletteColors.map { hex ->
                        runCatching { Color.parseColor(hex) }.getOrDefault(Color.parseColor("#291C0E"))
                    }
                    val res = wallpaperHelper.applyThemeWallpaperBitmap(
                        colors = colorInts,
                        wallpaperMode = validated.wallpaperMode,
                        whichScreen = WallpaperTarget.fromString(validated.wallpaperTarget),
                        width = widthPx.coerceAtLeast(720),
                        height = heightPx.coerceAtLeast(1280)
                    )
                    res.fold(
                        onSuccess = { msg ->
                            wallpaperApplied = true
                            wallpaperMsg = msg
                            appliedFeatures.add("System wallpaper (${validated.wallpaperTarget})")
                        },
                        onFailure = { err ->
                            wallpaperApplied = false
                            wallpaperMsg = err.message ?: "System wallpaper update restricted"
                            restrictedFeatures.add(wallpaperMsg)
                        }
                    )
                }
            }
        }

        val overallSuccess = persistedOk && (!applyWallpaper || wallpaperApplied)
        return ThemeApplyOutcome(
            success = overallSuccess,
            persistenceVerified = persistedOk,
            wallpaperApplied = wallpaperApplied,
            wallpaperMessage = wallpaperMsg,
            theme = validated,
            appliedFeatures = appliedFeatures,
            restrictedFeatures = restrictedFeatures
        )
    }

    fun resetToDefault(): ChromaTheme {
        val defaultTheme = ChromaTheme().validated()
        persistThemeBlocking(defaultTheme)
        _themeFlow.value = defaultTheme
        return defaultTheme
    }

    private fun readRawThemeFromDataStoreBlocking(): String? {
        return runCatching {
            runBlocking(Dispatchers.IO) {
                dataStore.data
                    .catch { ex ->
                        if (ex is IOException) emit(emptyPreferences()) else throw ex
                    }
                    .first()[KEY_SAVED_STATE_PREF]
            }
        }.getOrNull()
    }

    private fun loadPersistedTheme(): ChromaTheme {
        val dataStoreJson = readRawThemeFromDataStoreBlocking()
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

    private suspend fun persistThemeSuspend(theme: ChromaTheme): Boolean {
        return runCatching {
            val serialized = theme.toJson().toString()
            dataStore.edit { prefs ->
                prefs[KEY_SAVED_STATE_PREF] = serialized
            }
            val verified = dataStore.data.first()[KEY_SAVED_STATE_PREF]
            verified == serialized
        }.getOrDefault(false)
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
