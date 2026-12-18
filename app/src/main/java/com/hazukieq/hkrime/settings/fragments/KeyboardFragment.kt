package com.hazukieq.hkrime.settings.fragments

import com.hazukieq.hkrime.settings.tunePreferenceList

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import android.view.View
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.dialog.ModernListDialog
import com.hazukieq.hkrime.settings.components.CustomPhraseDialog
import com.hazukieq.hkrime.settings.components.CustomPhraseStore
import com.hazukieq.hkrime.settings.components.OnctCustomRule
import com.hazukieq.hkrime.settings.components.OnctCustomRulesDialog

class KeyboardFragment :
    PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.keyboard_preference)

        setHasOptionsMenu(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val trime = Trime.getServiceOrNull()
        val prefs = AppPrefs.defaultInstance()
        prefs.sync()
        when (key) {
            "keyboard__key_long_press_timeout",
            AppPrefs.Keyboard.SPACE_SCHEMA_LABEL,
            AppPrefs.Keyboard.IPA_KEYCAP_LABELS -> {
                trime?.resetKeyboard()
            }
            "keyboard__show_window" -> {
                val enabled = AppPrefs.defaultInstance().keyboard.popupWindowEnabled
                if (enabled) askOverlayPermissionIfNeeded()
                trime?.resetCandidate()
            }
            "keyboard__inline_preedit" -> {
                trime?.loadConfig()
            }
            AppPrefs.Keyboard.LEFT_RAIL_SYLLABLE_SORT -> {
                trime?.invalidateSyllableSort()
            }
            AppPrefs.Keyboard.GLOBAL_TRADITIONAL,
            AppPrefs.Keyboard.GLOBAL_EMOJI,
            AppPrefs.Keyboard.GLOBAL_YWZ,
            AppPrefs.Keyboard.GLOBAL_CUSTOM_PHRASE,
            AppPrefs.Keyboard.ONCT_FUZZY_M_N,
            AppPrefs.Keyboard.ONCT_FUZZY_P_T,
            AppPrefs.Keyboard.ONCT_FUZZY_N_NG,
            AppPrefs.Keyboard.ONCT_CORRECTIONS,
            AppPrefs.Keyboard.ONCT_CUSTOM_RULES -> {
                Hkrime.syncGlobalSwitches()
                trime?.resetCandidate()
                refreshOnctCustomRulesSummary()
            }
        }
    }
    /** 用戶開啟「顯示懸浮窗」但缺少懸浮窗權限時，就地說明並引導到系統設置頁（統一 Apple 卡片彈窗）。 */
    private fun askOverlayPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val ctx = context ?: return
        if (Settings.canDrawOverlays(ctx)) return
        var accepted = false
        val dialog = ModernListDialog.confirm(
            ctx,
            getString(R.string.keyboard__show_window_title),
            getString(R.string.alert_window_access_required),
        ) {
            accepted = true
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${ctx.packageName}"),
                    ),
                )
            }
        }
        dialog.setOnDismissListener {
            if (!accepted && !Settings.canDrawOverlays(ctx)) {
                preferenceManager.sharedPreferences
                    ?.edit()
                    ?.putBoolean(AppPrefs.Keyboard.FLOATING_WINDOW_ENABLED, false)
                    ?.apply()
                findPreference<androidx.preference.SwitchPreferenceCompat>(
                    AppPrefs.Keyboard.FLOATING_WINDOW_ENABLED,
                )?.isChecked = false
            }
        }
        dialog.show()
    }

    private fun refreshOnctCustomRulesSummary() {
        val pref = findPreference<Preference>(AppPrefs.Keyboard.ONCT_CUSTOM_RULES) ?: return
        val next = OnctCustomRule.summarize(AppPrefs.defaultInstance().keyboard.onctCustomRules)
        if (pref.summary != next) pref.summary = next
    }

    private fun refreshCustomPhraseSummary() {
        val pref = findPreference<Preference>(AppPrefs.Keyboard.CUSTOM_PHRASE_MANAGE) ?: return
        val next = CustomPhraseStore.summarize()
        if (pref.summary != next) pref.summary = next
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            AppPrefs.Keyboard.ONCT_CUSTOM_RULES -> {
                OnctCustomRulesDialog(requireContext()) {
                    refreshOnctCustomRulesSummary()
                }.show()
                true
            }
            AppPrefs.Keyboard.CUSTOM_PHRASE_MANAGE -> {
                CustomPhraseDialog(requireContext()) {
                    refreshCustomPhraseSummary()
                }.show()
                true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }
    override fun onResume() {
        super.onResume()
        refreshOnctCustomRulesSummary()
        refreshCustomPhraseSummary()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }
}
