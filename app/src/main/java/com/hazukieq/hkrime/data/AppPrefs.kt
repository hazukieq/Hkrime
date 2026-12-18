package com.hazukieq.hkrime.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.os.UserManagerCompat
import androidx.preference.PreferenceManager
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.ime.enums.InlineModeType
import java.lang.ref.WeakReference

/**
 * Helper class for an organized access to the shared preferences.
 */
class AppPrefs(
    context: Context
) {
    var shared: SharedPreferences = if (!UserManagerCompat.isUserUnlocked(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        context.createDeviceProtectedStorageContext().getSharedPreferences("shared_psfs", Context.MODE_PRIVATE)
    else
        PreferenceManager.getDefaultSharedPreferences(context)

    private val applicationContext: WeakReference<Context> = WeakReference(context.applicationContext)

    private val cacheBoolean: HashMap<String, Boolean> = hashMapOf()
    private val cacheInt: HashMap<String, Int> = hashMapOf()
    private val cacheString: HashMap<String, String> = hashMapOf()

    val general = General(this)
    val keyboard = Keyboard(this)
    val looks = Looks(this)
    val conf = Configuration(this)
    val other = Other(this)

    /**
     * Checks the cache if an entry for [key] exists, else calls [getPrefInternal] to retrieve the
     * value. The type is automatically derived from the given [default] value.
     * @return The value for [key] or [default].
     */
    private inline fun <reified T> getPref(key: String, default: T): T {
        return when {
            false is T -> {
                (cacheBoolean[key] ?: getPrefInternal(key, default)) as T
            }
            0 is T -> {
                (cacheInt[key] ?: getPrefInternal(key, default)) as T
            }
            "" is T -> {
                (cacheString[key] ?: getPrefInternal(key, default)) as T
            }
            else -> null as T
        }
    }

    /**
     * Fetches the value for [key] from the shared preferences, puts the value into the
     * corresponding cache and returns it.
     * @return The value for [key] or [default].
     */
    private inline fun <reified T> getPrefInternal(key: String, default: T): T {
        return when {
            false is T -> {
                val value = shared.getBoolean(key, default as Boolean)
                cacheBoolean[key] = value
                value as T
            }
            0 is T -> {
                val value = shared.getInt(key, default as Int)
                cacheInt[key] = value
                value as T
            }
            "" is T -> {
                val value = shared.getString(key, default as String) ?: (default as String)
                cacheString[key] = value
                value as T
            }
            else -> null as T
        }
    }

    /**
     * Sets the [value] for [key] in the shared preferences, puts the value into the corresponding
     * cache and returns it.
     */
    private inline fun <reified T> setPref(key: String, value: T) {
        when {
            false is T -> {
                shared.edit().putBoolean(key, value as Boolean).apply()
                cacheBoolean[key] = value as Boolean
            }
            0 is T -> {
                shared.edit().putInt(key, value as Int).apply()
                cacheInt[key] = value as Int
            }
            "" is T -> {
                shared.edit().putString(key, value as String).apply()
                cacheString[key] = value as String
            }
        }
    }

    companion object {
        private var defaultInstance: AppPrefs? = null

        @Synchronized
        fun initDefault(context: Context): AppPrefs {
            val instance = AppPrefs(context.applicationContext)
            defaultInstance = instance
            return instance
        }

        @JvmStatic
        fun defaultInstance(): AppPrefs {
            return defaultInstance
                ?: throw UninitializedPropertyAccessException(
                    """
                    Default preferences not initialized! Make sure to call initDefault()
                    before accessing the default preferences.
                    """.trimIndent()
                )
        }
    }

    /**
     * Tells the [PreferenceManager] to set the defined preferences to their default values, if
     * they have not been initialized yet.
     */
    fun initDefaultPreferences() {
        try {
            applicationContext.get()?.let { context ->
                PreferenceManager.setDefaultValues(context, R.xml.keyboard_preference, true)
                PreferenceManager.setDefaultValues(context, R.xml.looks_preference, true)
                PreferenceManager.setDefaultValues(context, R.xml.conf_preference, true)
            }
        } catch (e: Exception) {
            e.fillInStackTrace()
        }
    }

    /**
     * Syncs the system preference values and clears the cache.
     */
    fun sync() {
        cacheBoolean.clear()
        cacheInt.clear()
        cacheString.clear()
    }

    class General(private val prefs: AppPrefs) {
        companion object {
            const val LAST_VERSION_NAME = "general__last_version_name"
            const val LAST_ACTIVE_SCHEMA_ID = "general__last_active_schema_id"
            const val LAST_ACTIVE_KEYBOARD_TYPE = "general__last_active_keyboard_type"
            const val LAST_ACTIVE_LAYOUT_ID = "general__last_active_layout_id"
            const val LAST_ACTIVE_HW_SUPPORTED = "general__last_active_hw_supported"
        }
        var lastVersionName: String
            get() = prefs.getPref(LAST_VERSION_NAME, "")
            set(v) = prefs.setPref(LAST_VERSION_NAME, v)
        var lastActiveSchemaId: String
            get() = prefs.getPref(LAST_ACTIVE_SCHEMA_ID, "")
            set(v) = prefs.setPref(LAST_ACTIVE_SCHEMA_ID, v)
        var lastActiveKeyboardType: String
            get() = prefs.getPref(LAST_ACTIVE_KEYBOARD_TYPE, "")
            set(v) = prefs.setPref(LAST_ACTIVE_KEYBOARD_TYPE, v)
        var lastActiveLayoutId: String
            get() = prefs.getPref(LAST_ACTIVE_LAYOUT_ID, "")
            set(v) = prefs.setPref(LAST_ACTIVE_LAYOUT_ID, v)
        var lastActiveHardwareSupported: Boolean
            get() = prefs.getPref(LAST_ACTIVE_HW_SUPPORTED, true)
            set(v) = prefs.setPref(LAST_ACTIVE_HW_SUPPORTED, v)
    }

    /**
     *  Wrapper class of keyboard preferences.
     */
    class Keyboard(private val prefs: AppPrefs) {
        companion object {
            const val INLINE_PREEDIT_MODE = "keyboard__inline_preedit"
            const val FLOATING_WINDOW_ENABLED = "keyboard__show_window"
            const val SPACE_SCHEMA_LABEL = "keyboard__space_schema_label"
            const val IPA_KEYCAP_LABELS = "keyboard__ipa_keycap_labels"
            const val LEFT_RAIL_SYLLABLE_SORT = "keyboard__left_rail_syllable_sort"
            const val NEURAL_RERANKER_ENABLED = "keyboard__neural_reranker"
            const val RECORD_SENTENCES_ENABLED = "keyboard__record_sentences"
            const val GLOBAL_TRADITIONAL = "keyboard__global_traditional"
            const val GLOBAL_EMOJI = "keyboard__global_emoji"
            const val GLOBAL_YWZ = "keyboard__global_ywz"
            const val GLOBAL_CUSTOM_PHRASE = "keyboard__global_custom_phrase"
            const val CUSTOM_PHRASE_MANAGE = "keyboard__custom_phrase_manage"
            const val ONCT_FUZZY_M_N = "keyboard__onct_fuzzy_m_n"
            const val ONCT_FUZZY_P_T = "keyboard__onct_fuzzy_p_t"
            const val ONCT_FUZZY_N_NG = "keyboard__onct_fuzzy_n_ng"
            const val ONCT_CORRECTIONS = "keyboard__onct_corrections"
            const val ONCT_CUSTOM_RULES = "keyboard__onct_custom_rules"
            const val HW_KEYBOARD_MODE = "keyboard__hw_keyboard_mode"
            const val HW_CANDIDATE_ORIENTATION = "keyboard__hw_candidate_orientation"
            const val HW_CANDIDATE_COUNT = "keyboard__hw_candidate_count"
            const val HW_CANDIDATE_COMMENT_MODE = "keyboard__hw_candidate_comment_mode"
            const val HW_INLINE_PREEDIT = "keyboard__hw_inline_preedit"


            const val SOUND_ENABLED = "keyboard__key_sound"
            const val SOUND_VOLUME = "keyboard__key_sound_volume"

            const val VIBRATION_ENABLED = "keyboard__key_vibration"

            const val LONG_PRESS_TIMEOUT = "keyboard__key_long_press_timeout"
        }
        var inlinePreedit: InlineModeType
            get() = InlineModeType.fromString(prefs.getPref(INLINE_PREEDIT_MODE, "none"))
            set(v) = prefs.setPref(INLINE_PREEDIT_MODE, v)
        var spaceSchemaLabelEnabled: Boolean
            get() = prefs.getPref(SPACE_SCHEMA_LABEL, true)
            set(v) = prefs.setPref(SPACE_SCHEMA_LABEL, v)
        var ipaKeycapLabelsEnabled: Boolean
            get() = prefs.getPref(IPA_KEYCAP_LABELS, false)
            set(v) = prefs.setPref(IPA_KEYCAP_LABELS, v)
        var leftRailSyllableSort: String
            get() = prefs.getPref(LEFT_RAIL_SYLLABLE_SORT, "weight")
            set(v) = prefs.setPref(LEFT_RAIL_SYLLABLE_SORT, v)
        var neuralRerankerEnabled: Boolean
            get() = prefs.getPref(NEURAL_RERANKER_ENABLED, true)
            set(v) = prefs.setPref(NEURAL_RERANKER_ENABLED, v)

        fun isSchemaGrammarEnabled(schemaId: String?): Boolean =
            if (schemaId.isNullOrBlank()) true else prefs.getPref("schema__grammar__$schemaId", true)

        fun setSchemaGrammarEnabled(schemaId: String, enabled: Boolean) {
            if (schemaId.isNotBlank()) prefs.setPref("schema__grammar__$schemaId", enabled)
        }

        fun isSchemaNeuralMandarinEnabled(schemaId: String?): Boolean =
            if (schemaId.isNullOrBlank()) false else prefs.getPref("schema__neural_mandarin__$schemaId", false)

        fun setSchemaNeuralMandarinEnabled(schemaId: String, enabled: Boolean) {
            if (schemaId.isNotBlank()) prefs.setPref("schema__neural_mandarin__$schemaId", enabled)
        }
        val recordSentencesEnabled: Boolean
            get() = prefs.getPref(RECORD_SENTENCES_ENABLED, true)
        var globalTraditionalOutput: Boolean
            get() = prefs.getPref(GLOBAL_TRADITIONAL, false)
            set(v) = prefs.setPref(GLOBAL_TRADITIONAL, v)
        var globalEmojiEnabled: Boolean
            get() = prefs.getPref(GLOBAL_EMOJI, true)
            set(v) = prefs.setPref(GLOBAL_EMOJI, v)
        var globalYwzEnabled: Boolean
            get() = prefs.getPref(GLOBAL_YWZ, true)
            set(v) = prefs.setPref(GLOBAL_YWZ, v)
        var globalCustomPhraseEnabled: Boolean
            get() = prefs.getPref(GLOBAL_CUSTOM_PHRASE, true)
            set(v) = prefs.setPref(GLOBAL_CUSTOM_PHRASE, v)
        var onctFuzzyMN: Boolean
            get() = prefs.getPref(ONCT_FUZZY_M_N, false)
            set(v) = prefs.setPref(ONCT_FUZZY_M_N, v)
        var onctFuzzyPT: Boolean
            get() = prefs.getPref(ONCT_FUZZY_P_T, false)
            set(v) = prefs.setPref(ONCT_FUZZY_P_T, v)
        var onctFuzzyNNg: Boolean
            get() = prefs.getPref(ONCT_FUZZY_N_NG, false)
            set(v) = prefs.setPref(ONCT_FUZZY_N_NG, v)
        var onctCorrections: Boolean
            get() = prefs.getPref(ONCT_CORRECTIONS, false)
            set(v) = prefs.setPref(ONCT_CORRECTIONS, v)
        var onctCustomRules: String
            get() = prefs.getPref(ONCT_CUSTOM_RULES, "")
            set(v) = prefs.setPref(ONCT_CUSTOM_RULES, v)
        var hwKeyboardMode: Boolean
            get() = prefs.getPref(HW_KEYBOARD_MODE, true)
            set(v) = prefs.setPref(HW_KEYBOARD_MODE, v)
        var hwCandidateOrientation: String
            get() = prefs.getPref(HW_CANDIDATE_ORIENTATION, "horizontal")
            set(v) = prefs.setPref(HW_CANDIDATE_ORIENTATION, v)
        var hwCandidateCount: Int
            get() = prefs.getPref(HW_CANDIDATE_COUNT, 5).coerceIn(3, 9)
            set(v) = prefs.setPref(HW_CANDIDATE_COUNT, v.coerceIn(3, 9))
        var hwCandidateCommentMode: String
            get() = prefs.getPref(HW_CANDIDATE_COMMENT_MODE, "auto")
            set(v) = prefs.setPref(HW_CANDIDATE_COMMENT_MODE, v)
        var hwInlinePreedit: InlineModeType
            get() = InlineModeType.fromString(prefs.getPref(HW_INLINE_PREEDIT, "preview"))
            set(v) = prefs.setPref(HW_INLINE_PREEDIT, v)
        var hwInlinePreeditRaw: String
            get() = prefs.getPref(HW_INLINE_PREEDIT, "preview")
            set(v) = prefs.setPref(HW_INLINE_PREEDIT, v)
        var popupWindowEnabled: Boolean = false
            get() = prefs.getPref(FLOATING_WINDOW_ENABLED, true)
            private set

        var soundEnabled: Boolean = false
            get() = prefs.getPref(SOUND_ENABLED, false)
            private set
        var soundVolume: Int = -1
            get() = prefs.getPref(SOUND_VOLUME, -1)
            private set
        var vibrationEnabled: Boolean = false
            get() = prefs.getPref(VIBRATION_ENABLED, false)
            private set
        var longPressTimeout: Int = 300
            get() = prefs.getPref(LONG_PRESS_TIMEOUT, 300)
            private set
    }

    /**
     *  Wrapper class of keyboard appearance preferences.
     */
    class Looks(private val prefs: AppPrefs) {
        companion object {
            const val SELECTED_THEME = "looks__selected_theme"
            const val SELECTED_COLOR = "looks__selected_color_scheme"
            const val SELECTED_KEYBOARD_LAYOUT_PREFIX = "looks__keyboard_layout__"
            const val SYMBOL_TAB_ORDER = "looks__symbol_tab_order"
            const val SYMBOL_TAB_HIDDEN = "looks__symbol_tab_hidden"
            const val AUTO_DARK = "looks__auto_dark"
        }
        var selectedTheme: String
            get() = prefs.getPref(SELECTED_THEME, "hakka.trime")
            set(v) = prefs.setPref(SELECTED_THEME, v)
        var selectedColor: String
            get() = prefs.getPref(SELECTED_COLOR, "default")
            set(v) = prefs.setPref(SELECTED_COLOR, v)
        fun selectedKeyboardLayout(schemaId: String?): String {
            if (schemaId.isNullOrBlank()) return ""
            return prefs.getPref(SELECTED_KEYBOARD_LAYOUT_PREFIX + schemaId, "")
        }
        fun setSelectedKeyboardLayout(schemaId: String?, layoutId: String?) {
            if (schemaId.isNullOrBlank()) return
            prefs.setPref(SELECTED_KEYBOARD_LAYOUT_PREFIX + schemaId, layoutId?.trim().orEmpty())
        }
        var symbolTabOrder: List<String>
            get() = prefs.getPref(SYMBOL_TAB_ORDER, "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            set(v) = prefs.setPref(SYMBOL_TAB_ORDER, v.joinToString(","))
        var symbolTabHidden: Set<String>
            get() = prefs.getPref(SYMBOL_TAB_HIDDEN, "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            set(v) = prefs.setPref(SYMBOL_TAB_HIDDEN, v.joinToString(","))
        var autoDark: Boolean = false
            get() = prefs.getPref(AUTO_DARK, false)
            private set
    }

    /**
     *  Wrapper class of configuration settings.
     */
    class Configuration(private val prefs: AppPrefs) {
        companion object {
            const val SHARED_DATA_DIR = "conf__shared_data_dir"
            const val USER_DATA_DIR = "conf__user_data_dir"

            /**
             * 默認數據目錄名。
             */
            const val DEFAULT_DIR_NAME = "hkrime"
        }

        /**
         * 將以 /rime 結尾的配置路徑轉成同父目錄下的 /hkrime，並寫回偏好。
         */
        private fun migrateLegacyDefaultDir(raw: String): String {
            if (!raw.endsWith("/rime")) return raw
            return raw.substringBeforeLast("/rime") + "/" + DEFAULT_DIR_NAME
        }

        private fun dirPref(key: String, default_: String): String {
            val raw = prefs.getPref(key, default_)
            val migrated = migrateLegacyDefaultDir(raw)
            if (migrated != raw) prefs.setPref(key, migrated)
            return migrated
        }

        /**
         * shared 與 user 默認都在 /sdcard/hkrime，供部署及用戶直接維護配置。
         */
        var sharedDataDir: String
            get() = dirPref(SHARED_DATA_DIR, "/sdcard/$DEFAULT_DIR_NAME")
            set(v) = prefs.setPref(SHARED_DATA_DIR, v)
        /**
         * 用戶目錄可配置，默認與 shared 相同。
         */
        var userDataDir: String
            get() = dirPref(USER_DATA_DIR, "/sdcard/$DEFAULT_DIR_NAME")
            set(v) = prefs.setPref(USER_DATA_DIR, v)
    }

    /**
     *  Wrapper class of configuration settings.
     */
    class Other(private val prefs: AppPrefs) {
        companion object {
            const val UI_MODE = "other__ui_mode"
            const val DESTROY_ON_QUIT = "other__destroy_on_quit"
            const val OPENCC_ENABLED = "other__opencc_enabled"
        }
        var uiMode: String
            get() = prefs.getPref(UI_MODE, "auto")
            set(v) = prefs.setPref(UI_MODE, v)
        var destroyOnQuit: Boolean = false
            get() = prefs.getPref(DESTROY_ON_QUIT, false)
            private set
        var openccEnabled: Boolean
            get() = prefs.getPref(OPENCC_ENABLED, false)
            set(v) = prefs.setPref(OPENCC_ENABLED, v)
    }
}
