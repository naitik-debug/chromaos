package com.example.data

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

class WallpaperHelper(private val context: Context) {

    data class WallpaperApplyResult(
        val success: Boolean,
        val homeApplied: Boolean,
        val lockApplied: Boolean,
        val message: String,
        val restrictionReason: String = "",
        val previewDataUri: String = ""
    )

    suspend fun applyWallpaper(
        imageUri: Uri,
        whichScreen: WallpaperTarget = WallpaperTarget.BOTH
    ): Result<String> = applyWallpaperWithPreview(imageUri, whichScreen).map { it.message }

    suspend fun applyWallpaperWithPreview(
        imageUri: Uri,
        whichScreen: WallpaperTarget = WallpaperTarget.BOTH
    ): Result<WallpaperApplyResult> = withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver
            val inputStream = contentResolver.openInputStream(imageUri)
                ?: return@withContext Result.failure(Exception("Cannot open selected image stream."))

            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(inputStream, null, options)
            inputStream.close()

            var inSampleSize = 1
            val maxDimension = 2048
            while (options.outWidth / inSampleSize > maxDimension || options.outHeight / inSampleSize > maxDimension) {
                inSampleSize *= 2
            }

            val decodeStream = contentResolver.openInputStream(imageUri)
                ?: return@withContext Result.failure(Exception("Cannot read image stream for decoding."))
            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeStream(decodeStream, null, decodeOptions)
            decodeStream.close()

            if (bitmap == null) {
                return@withContext Result.failure(Exception("Failed to decode image data into valid bitmap."))
            }

            val wallpaperManager = runCatching { WallpaperManager.getInstance(context) }.getOrNull()
                ?: run {
                    bitmap.recycle()
                    return@withContext Result.failure(Exception("Wallpaper service unavailable on this device."))
                }

            val restriction = checkWallpaperAllowed(wallpaperManager)
            if (restriction != null) {
                bitmap.recycle()
                return@withContext Result.failure(Exception(restriction))
            }

            // Cache a durable high-res copy on disk so re-applying "custom" wallpaper later works reliably
            saveCustomWallpaperFile(bitmap)
            val previewDataUri = createCompactPreviewDataUri(bitmap)

            val outcome = applyBitmapToTarget(wallpaperManager, bitmap, whichScreen)
            bitmap.recycle()

            if (!outcome.success) {
                return@withContext Result.failure(Exception(outcome.message))
            }
            Result.success(outcome.copy(previewDataUri = previewDataUri))
        } catch (e: SecurityException) {
            Result.failure(Exception("Permission denied by system: Device restricted setting wallpaper."))
        } catch (e: Exception) {
            Result.failure(Exception("Failed to apply wallpaper: ${e.localizedMessage ?: "Device restriction"}"))
        }
    }

    suspend fun applySavedCustomWallpaper(
        whichScreen: WallpaperTarget,
        fallbackDataUri: String = ""
    ): WallpaperApplyResult = withContext(Dispatchers.IO) {
        try {
            val wallpaperManager = runCatching { WallpaperManager.getInstance(context) }.getOrNull()
                ?: return@withContext WallpaperApplyResult(
                    success = false,
                    homeApplied = false,
                    lockApplied = false,
                    message = "WallpaperManager unavailable on this device profile",
                    restrictionReason = "WallpaperManager unavailable"
                )

            val restriction = checkWallpaperAllowed(wallpaperManager)
            if (restriction != null) {
                return@withContext WallpaperApplyResult(
                    success = false,
                    homeApplied = false,
                    lockApplied = false,
                    message = restriction,
                    restrictionReason = restriction
                )
            }

            val diskFile = getCustomWallpaperFile()
            val bitmap: Bitmap? = if (diskFile.exists() && diskFile.length() > 0L) {
                BitmapFactory.decodeFile(diskFile.absolutePath)
            } else {
                decodeDataUriBitmap(fallbackDataUri)
            }

            if (bitmap == null) {
                return@withContext WallpaperApplyResult(
                    success = false,
                    homeApplied = false,
                    lockApplied = false,
                    message = "No custom wallpaper image found on device; please pick a photo.",
                    restrictionReason = "No custom wallpaper image selected"
                )
            }

            val outcome = applyBitmapToTarget(wallpaperManager, bitmap, whichScreen)
            bitmap.recycle()
            outcome
        } catch (e: SecurityException) {
            WallpaperApplyResult(
                success = false,
                homeApplied = false,
                lockApplied = false,
                message = "Wallpaper permission denied by system",
                restrictionReason = "System wallpaper permission denied"
            )
        } catch (e: Exception) {
            WallpaperApplyResult(
                success = false,
                homeApplied = false,
                lockApplied = false,
                message = e.localizedMessage ?: "Failed to restore custom wallpaper",
                restrictionReason = e.localizedMessage ?: "Custom wallpaper failure"
            )
        }
    }

    suspend fun applyThemeWallpaperBitmap(
        colors: List<Int>,
        wallpaperMode: String,
        whichScreen: WallpaperTarget,
        width: Int,
        height: Int
    ): Result<String> {
        val outcome = applyThemeWallpaperDetailed(colors, wallpaperMode, whichScreen, width, height)
        return if (outcome.success) {
            Result.success(outcome.message)
        } else {
            Result.failure(Exception(outcome.message))
        }
    }

    suspend fun applyThemeWallpaperDetailed(
        colors: List<Int>,
        wallpaperMode: String,
        whichScreen: WallpaperTarget,
        width: Int,
        height: Int
    ): WallpaperApplyResult = withContext(Dispatchers.IO) {
        try {
            val wallpaperManager = runCatching { WallpaperManager.getInstance(context) }.getOrNull()
                ?: return@withContext WallpaperApplyResult(
                    success = false,
                    homeApplied = false,
                    lockApplied = false,
                    message = "WallpaperManager unavailable on this profile",
                    restrictionReason = "WallpaperManager unavailable"
                )

            val restriction = checkWallpaperAllowed(wallpaperManager)
            if (restriction != null) {
                return@withContext WallpaperApplyResult(
                    success = false,
                    homeApplied = false,
                    lockApplied = false,
                    message = restriction,
                    restrictionReason = restriction
                )
            }

            val c1 = colors.getOrElse(0) { Color.parseColor("#291C0E") }
            val c2 = colors.getOrElse(1) { Color.parseColor("#6E473B") }
            val c3 = colors.getOrElse(2) { Color.parseColor("#A78D78") }
            val c4 = colors.getOrElse(3) { Color.parseColor("#BEB5A9") }
            val c5 = colors.getOrElse(4) { Color.parseColor("#E1D4C2") }

            val w = width.coerceIn(720, 1440)
            val h = height.coerceIn(1280, 3200)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            when (wallpaperMode.lowercase()) {
                "oled" -> {
                    canvas.drawColor(Color.parseColor("#050506"))
                }
                "botanical" -> {
                    val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f, 0f, w * 0.4f, h.toFloat(),
                            c1, Color.parseColor("#091410"),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)

                    val glowTop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            w * 0.2f, h * 0.2f, w * 0.65f,
                            withAlpha(c3, 110), Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(w * 0.2f, h * 0.2f, w * 0.65f, glowTop)

                    val glowBottom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            w * 0.8f, h * 0.75f, w * 0.7f,
                            withAlpha(c5, 120), Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(w * 0.8f, h * 0.75f, w * 0.7f, glowBottom)
                }
                else -> {
                    val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f, 0f, w * 0.35f, h.toFloat(),
                            intArrayOf(c1, c2, c5),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)

                    val orbTop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            w * 0.8f, h * 0.18f, w * 0.68f,
                            withAlpha(c3, 135), Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(w * 0.8f, h * 0.18f, w * 0.68f, orbTop)

                    val orbBottom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            w * 0.18f, h * 0.82f, w * 0.72f,
                            withAlpha(c4, 110), Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(w * 0.18f, h * 0.82f, w * 0.72f, orbBottom)
                }
            }

            val outcome = applyBitmapToTarget(wallpaperManager, bitmap, whichScreen)
            bitmap.recycle()
            outcome
        } catch (e: SecurityException) {
            WallpaperApplyResult(
                success = false,
                homeApplied = false,
                lockApplied = false,
                message = "Wallpaper permission denied by system.",
                restrictionReason = "System wallpaper permission denied"
            )
        } catch (e: Exception) {
            WallpaperApplyResult(
                success = false,
                homeApplied = false,
                lockApplied = false,
                message = "Wallpaper error: ${e.localizedMessage ?: "Device restriction"}",
                restrictionReason = e.localizedMessage ?: "Device wallpaper restriction"
            )
        }
    }

    private fun checkWallpaperAllowed(wallpaperManager: WallpaperManager): String? {
        if (!wallpaperManager.isWallpaperSupported) {
            return "Wallpapers are not supported on this device/ROM profile."
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !wallpaperManager.isSetWallpaperAllowed) {
            return "System policy restricts changing the wallpaper on this profile."
        }
        return null
    }

    private fun applyBitmapToTarget(
        wallpaperManager: WallpaperManager,
        bitmap: Bitmap,
        whichScreen: WallpaperTarget
    ): WallpaperApplyResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return when (whichScreen) {
                WallpaperTarget.HOME -> {
                    val resId = wallpaperManager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM)
                    val ok = resId != 0
                    WallpaperApplyResult(
                        success = ok,
                        homeApplied = ok,
                        lockApplied = false,
                        message = if (ok) "System wallpaper updated (Home Screen)" else "Home Screen wallpaper refused by system (result 0)",
                        restrictionReason = if (ok) "" else "Home Screen wallpaper returned 0"
                    )
                }
                WallpaperTarget.LOCK -> {
                    val resId = wallpaperManager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
                    val ok = resId != 0
                    WallpaperApplyResult(
                        success = ok,
                        homeApplied = false,
                        lockApplied = ok,
                        message = if (ok) "System wallpaper updated (Lock Screen)" else "Lock Screen wallpaper was blocked by Android/Realme Lock Screen settings",
                        restrictionReason = if (ok) "" else "Lock Screen wallpaper refused by system/OEM Lock Screen Magazine"
                    )
                }
                WallpaperTarget.BOTH -> {
                    val homeRes = wallpaperManager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM)
                    val lockRes = runCatching {
                        wallpaperManager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
                    }.getOrDefault(0)
                    val homeOk = homeRes != 0
                    val lockOk = lockRes != 0
                    when {
                        homeOk && lockOk -> WallpaperApplyResult(
                            success = true,
                            homeApplied = true,
                            lockApplied = true,
                            message = "System wallpaper updated (Home & Lock)"
                        )
                        homeOk && !lockOk -> WallpaperApplyResult(
                            success = true,
                            homeApplied = true,
                            lockApplied = false,
                            message = "Home wallpaper updated (Lock Screen wallpaper controlled by OEM)",
                            restrictionReason = "Lock Screen wallpaper was blocked or overridden by Realme UI Lock Screen Magazine"
                        )
                        !homeOk && lockOk -> WallpaperApplyResult(
                            success = true,
                            homeApplied = false,
                            lockApplied = true,
                            message = "Lock Screen wallpaper updated (Home wallpaper blocked)",
                            restrictionReason = "Home Screen wallpaper refused by system"
                        )
                        else -> WallpaperApplyResult(
                            success = false,
                            homeApplied = false,
                            lockApplied = false,
                            message = "System refused both Home and Lock Screen wallpaper updates",
                            restrictionReason = "WallpaperManager.setBitmap returned 0 for Home and Lock"
                        )
                    }
                }
            }
        } else {
            wallpaperManager.setBitmap(bitmap)
            return WallpaperApplyResult(
                success = true,
                homeApplied = true,
                lockApplied = false,
                message = "System wallpaper updated (Home Screen)"
            )
        }
    }

    private fun getCustomWallpaperFile(): File {
        return File(context.filesDir, "chromaos_custom_wallpaper.jpg")
    }

    private fun saveCustomWallpaperFile(bitmap: Bitmap) {
        runCatching {
            val file = getCustomWallpaperFile()
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
        }
    }

    private fun decodeDataUriBitmap(dataUri: String): Bitmap? {
        if (dataUri.isBlank()) return null
        return runCatching {
            val commaIdx = dataUri.indexOf(',')
            val b64 = if (commaIdx >= 0) dataUri.substring(commaIdx + 1) else dataUri
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private fun createCompactPreviewDataUri(source: Bitmap): String {
        val maxPreviewDim = 540
        val scale = minOf(
            maxPreviewDim.toFloat() / source.width.coerceAtLeast(1),
            maxPreviewDim.toFloat() / source.height.coerceAtLeast(1),
            1f
        )
        val previewW = (source.width * scale).toInt().coerceAtLeast(1)
        val previewH = (source.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(source, previewW, previewH, true)
        } else {
            source
        }

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
        if (scaled !== source) {
            scaled.recycle()
        }
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}

enum class WallpaperTarget {
    HOME,
    LOCK,
    BOTH;

    companion object {
        fun fromString(raw: String?): WallpaperTarget {
            return when (raw?.trim()?.lowercase()) {
                "home" -> HOME
                "lock" -> LOCK
                else -> BOTH
            }
        }
    }
}
