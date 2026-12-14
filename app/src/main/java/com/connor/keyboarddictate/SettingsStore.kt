package com.connor.keyboarddictate

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.roundToInt

/**
 * Private shared preferences. Android keeps this directory across updates of
 * the same package name and signing key, and drops it only on uninstall.
 * [android:allowBackup] is false so the API key is not copied into backups.
 */
class SettingsStore(context: Context, private val cipher: SecretCipher = KeystoreCipher()) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(): Settings = Settings(
        apiKey = prefs.getString(KEY_API, "") ?: "",
        model = prefs.getString(KEY_MODEL, null)?.ifBlank { null } ?: DEFAULT_MODEL,
        endpoint = prefs.getString(KEY_ENDPOINT, null)?.ifBlank { null } ?: DEFAULT_ENDPOINT,
        couchUrl = prefs.getString(KEY_SYNC_URL, null)?.ifBlank { null } ?: "",
        couchUser = prefs.getString(KEY_SYNC_USER, null)?.ifBlank { null } ?: "",
        couchPassword = prefs.getString(KEY_SYNC_PASSWORD, null)?.ifBlank { null }
            ?.let { runCatching { cipher.decrypt(it) }.getOrNull() }
            ?: "",
        couchDb = prefs.getString(KEY_COUCH_DB, null)?.ifBlank { null } ?: DEFAULT_COUCH_DB,
    )

    fun save(settings: Settings) {
        prefs.edit()
            .putString(KEY_API, settings.apiKey)
            .putString(KEY_MODEL, settings.model)
            .putString(KEY_ENDPOINT, settings.endpoint)
            .putString(KEY_SYNC_URL, settings.couchUrl)
            .putString(KEY_SYNC_USER, settings.couchUser)
            .putString(
                KEY_SYNC_PASSWORD,
                if (settings.couchPassword.isBlank()) ""
                else cipher.encrypt(settings.couchPassword),
            )
            .putString(KEY_COUCH_DB, settings.couchDb)
            .apply()
    }

    /** True when the template/replacement sync has its server settings. */
    fun couchConfigured(settings: Settings = get()): Boolean =
        settings.couchUrl.isNotBlank() && settings.couchUser.isNotBlank() &&
            settings.couchPassword.isNotBlank()

    fun buttonSizeDp(): Int = snapButtonDp(prefs.getInt(KEY_BTN_SIZE, DEFAULT_BUTTON_DP))

    /** Idle background color (ARGB). Recording/transcribing keep status colors. */
    fun buttonBgColor(): Int = prefs.getInt(KEY_BTN_BG, DEFAULT_BUTTON_BG)

    /** Idle microphone glyph color (ARGB), independent of the background. */
    fun buttonFgColor(): Int = prefs.getInt(KEY_BTN_FG, DEFAULT_BUTTON_FG)

    /** Whole-button opacity, percent. Applies in every phase. */
    fun buttonOpacityPercent(): Int =
        snapOpacityPercent(prefs.getInt(KEY_BTN_OPACITY, DEFAULT_BUTTON_OPACITY))

    fun saveButtonBgColor(argb: Int) {
        prefs.edit().putInt(KEY_BTN_BG, argb or (0xFF shl 24)).apply()
    }

    fun saveButtonFgColor(argb: Int) {
        prefs.edit().putInt(KEY_BTN_FG, argb or (0xFF shl 24)).apply()
    }

    fun saveButtonOpacityPercent(percent: Int) {
        prefs.edit().putInt(KEY_BTN_OPACITY, snapOpacityPercent(percent)).apply()
    }

    /**
     * Write [button_size_dp]. If the user has dragged the mic, rewrite the
     * saved top-left so the button's center stays put as the diameter changes.
     */
    fun saveButtonSizeDp(
        dp: Int,
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        statusTop: Int,
        marginPx: Int,
    ) {
        val newDp = snapButtonDp(dp)
        val oldDp = buttonSizeDp()
        val edit = prefs.edit().putInt(KEY_BTN_SIZE, newDp)
        if (newDp != oldDp) {
            val saved = buttonAnchor()
            if (saved != null && density > 0f && screenWidth > 0 && screenHeight > 0) {
                val oldPx = (oldDp * density).toInt()
                val newPx = (newDp * density).toInt()
                val oldX = (saved.first * screenWidth).toInt()
                val oldY = (saved.second * screenHeight).toInt()
                val kept = ButtonPlacement.keepCenter(
                    oldX = oldX,
                    oldY = oldY,
                    oldSize = oldPx,
                    newSize = newPx,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    statusTop = statusTop,
                    margin = marginPx,
                )
                edit.putFloat(KEY_BTN_X, kept.x.toFloat() / screenWidth)
                    .putFloat(KEY_BTN_Y, kept.y.toFloat() / screenHeight)
            }
        }
        edit.apply()
    }

    /** Top-left of the mic as fractions of the screen it was dragged on. */
    fun buttonAnchor(): Pair<Float, Float>? {
        if (!prefs.contains(KEY_BTN_X) || !prefs.contains(KEY_BTN_Y)) return null
        val x = prefs.getFloat(KEY_BTN_X, Float.NaN)
        val y = prefs.getFloat(KEY_BTN_Y, Float.NaN)
        if (!x.isFinite() || !y.isFinite()) return null
        return x to y
    }

    fun saveButtonAnchor(x: Int, y: Int, screenWidth: Int, screenHeight: Int) {
        if (screenWidth <= 0 || screenHeight <= 0) return
        prefs.edit()
            .putFloat(KEY_BTN_X, x.toFloat() / screenWidth)
            .putFloat(KEY_BTN_Y, y.toFloat() / screenHeight)
            .commit()
    }

    fun proofreadModel(): String =
        prefs.getString(KEY_PROOFREAD_MODEL, null)?.ifBlank { null } ?: DEFAULT_PROOFREAD_MODEL

    fun proofreadEndpoint(): String =
        prefs.getString(KEY_PROOFREAD_ENDPOINT, null)?.ifBlank { null } ?: DEFAULT_PROOFREAD_ENDPOINT

    fun saveProofreadModel(model: String) {
        prefs.edit().putString(KEY_PROOFREAD_MODEL, model).apply()
    }

    fun saveProofreadEndpoint(endpoint: String) {
        prefs.edit().putString(KEY_PROOFREAD_ENDPOINT, endpoint).apply()
    }

    /** Update only the sync-server settings, keeping everything else. */
    fun saveCouch(url: String, user: String, password: String, db: String) {
        save(
            get().copy(
                couchUrl = url,
                couchUser = user,
                couchPassword = password,
                couchDb = db,
            )
        )
    }

    fun register(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregister(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    data class Settings(
        val apiKey: String,
        val model: String,
        val endpoint: String,
        val couchUrl: String = "",
        val couchUser: String = "",
        val couchPassword: String = "",
        val couchDb: String = DEFAULT_COUCH_DB,
    )

    companion object {
        const val PREFS = "settings"
        const val KEY_API = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_ENDPOINT = "endpoint"
        const val KEY_SYNC_URL = "sync_url"
        const val KEY_SYNC_USER = "sync_user"
        const val KEY_SYNC_PASSWORD = "sync_password_enc"
        const val KEY_COUCH_DB = "couch_db"
        const val KEY_BTN_SIZE = "button_size_dp"
        const val KEY_BTN_BG = "button_bg_color"
        const val KEY_BTN_FG = "button_fg_color"
        const val KEY_BTN_OPACITY = "button_opacity"
        private const val KEY_BTN_X = "button_x_frac"
        private const val KEY_BTN_Y = "button_y_frac"
        const val DEFAULT_MODEL = "whisper-large-v3-turbo"
        const val DEFAULT_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val DEFAULT_COUCH_DB = "float-dictate-templates"
        const val KEY_PROOFREAD_MODEL = "proofread_model"
        const val KEY_PROOFREAD_ENDPOINT = "proofread_endpoint"
        const val DEFAULT_PROOFREAD_MODEL = "openai/gpt-oss-20b"
        const val DEFAULT_PROOFREAD_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"
        const val DEFAULT_BUTTON_DP = 56
        const val MIN_BUTTON_DP = 24
        const val MAX_BUTTON_DP = 96
        const val BUTTON_DP_STEP = 4
        const val BUTTON_PAD_AT_DEFAULT_DP = 14
        const val DEFAULT_BUTTON_BG = 0xFF1565C0.toInt()
        const val DEFAULT_BUTTON_FG = 0xFFFFFFFF.toInt()
        const val MIN_BUTTON_OPACITY = 20
        const val MAX_BUTTON_OPACITY = 100
        const val DEFAULT_BUTTON_OPACITY = 100
        const val BUTTON_OPACITY_STEP = 5

        fun snapButtonDp(value: Int): Int {
            val clamped = value.coerceIn(MIN_BUTTON_DP, MAX_BUTTON_DP)
            val n = ((clamped - MIN_BUTTON_DP).toFloat() / BUTTON_DP_STEP).roundToInt()
            return (MIN_BUTTON_DP + n * BUTTON_DP_STEP).coerceIn(MIN_BUTTON_DP, MAX_BUTTON_DP)
        }

        fun snapOpacityPercent(value: Int): Int {
            val clamped = value.coerceIn(MIN_BUTTON_OPACITY, MAX_BUTTON_OPACITY)
            val n = ((clamped - MIN_BUTTON_OPACITY).toFloat() / BUTTON_OPACITY_STEP).roundToInt()
            return (MIN_BUTTON_OPACITY + n * BUTTON_OPACITY_STEP)
                .coerceIn(MIN_BUTTON_OPACITY, MAX_BUTTON_OPACITY)
        }

        fun opacityFraction(percent: Int): Float = snapOpacityPercent(percent) / 100f

        fun paddingDp(sizeDp: Int): Int {
            val size = snapButtonDp(sizeDp)
            return (BUTTON_PAD_AT_DEFAULT_DP * size) / DEFAULT_BUTTON_DP
        }
    }
}
