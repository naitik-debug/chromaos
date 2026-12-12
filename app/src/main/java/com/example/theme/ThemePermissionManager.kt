package com.example.theme

import android.app.WallpaperManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class ThemePermissionManager(private val context: Context) {

    data class SystemCapabilities(
        val canWriteSystemSettings: Boolean,
        val hasBluetoothConnect: Boolean,
        val isWallpaperSupported: Boolean,
        val isSetWallpaperAllowed: Boolean,
        val isDefaultHomeLauncher: Boolean,
        val deviceManufacturer: String,
        val deviceModel: String,
        val androidRelease: String,
        val sdkInt: Int,
        val oemLimitations: List<String>
    ) {
        fun toJsonString(): String {
            return JSONObject().apply {
                put("canWriteSystemSettings", canWriteSystemSettings)
                put("hasBluetoothConnect", hasBluetoothConnect)
                put("isWallpaperSupported", isWallpaperSupported)
                put("isSetWallpaperAllowed", isSetWallpaperAllowed)
                put("isDefaultHomeLauncher", isDefaultHomeLauncher)
                put("deviceManufacturer", deviceManufacturer)
                put("deviceModel", deviceModel)
                put("androidRelease", androidRelease)
                put("sdkInt", sdkInt)
                put("oemLimitations", JSONArray(oemLimitations))
            }.toString()
        }
    }

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasWriteSettingsPermission(): Boolean = Settings.System.canWrite(context)

    fun isDefaultHomeLauncher(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val res = context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        return res?.activityInfo?.packageName == context.packageName
    }

    fun isWallpaperSupported(): Boolean {
        val wm = runCatching { WallpaperManager.getInstance(context) }.getOrNull() ?: return false
        return wm.isWallpaperSupported
    }

    fun isSetWallpaperAllowed(): Boolean {
        val wm = runCatching { WallpaperManager.getInstance(context) }.getOrNull() ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            wm.isWallpaperSupported && wm.isSetWallpaperAllowed
        } else {
            wm.isWallpaperSupported
        }
    }

    fun inspectCapabilities(): SystemCapabilities {
        val canWrite = hasWriteSettingsPermission()
        val hasBt = hasBluetoothPermission()
        val wpSupported = isWallpaperSupported()
        val wpAllowed = isSetWallpaperAllowed()
        val isHome = isDefaultHomeLauncher()

        val limitations = mutableListOf(
            "Realme UI / Android 13 status bar, system notification shade, and Quick Settings cannot be replaced by a third-party app.",
            "Android Keyguard / biometric lock screen remains managed by the operating system.",
            "System-wide fonts and third-party launcher icons outside ChromaOS require OEM theme store privileges."
        )
        if (!wpAllowed) {
            limitations.add(0, "Device policy or profile currently disallows modifying system wallpaper.")
        }
        if (!canWrite) {
            limitations.add("System-wide screen brightness requires 'Modify system settings' permission; window brightness fallback is active.")
        }
        if (!isHome) {
            limitations.add("ChromaOS is not currently the Default Home App; Home layout/icon pack changes apply inside ChromaOS or once set as Home Launcher.")
        }

        return SystemCapabilities(
            canWriteSystemSettings = canWrite,
            hasBluetoothConnect = hasBt,
            isWallpaperSupported = wpSupported,
            isSetWallpaperAllowed = wpAllowed,
            isDefaultHomeLauncher = isHome,
            deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
            deviceModel = Build.MODEL ?: "Unknown",
            androidRelease = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            oemLimitations = limitations
        )
    }

    fun getCapabilitiesJson(): String = inspectCapabilities().toJsonString()
}
