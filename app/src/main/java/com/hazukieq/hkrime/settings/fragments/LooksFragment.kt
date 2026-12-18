package com.hazukieq.hkrime.settings.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.forEach
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.settings.components.ColorPickerDialog
import com.hazukieq.hkrime.settings.tunePreferenceList

class LooksFragment :
    PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.looks_preference)
        findPreference<ListPreference>("other__ui_mode")?.setOnPreferenceChangeListener { _, newValue ->
            val uiMode = when (newValue) {
                "auto" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
            }
            AppCompatDelegate.setDefaultNightMode(uiMode)
            true
        }

        setHasOptionsMenu(true)
    }

    override fun onResume() {
        super.onResume()
        refreshSelectedColorSummary()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        AppPrefs.defaultInstance().sync()
        when (key) {
            AppPrefs.Looks.AUTO_DARK -> {
                Trime.getServiceOrNull()?.initKeyboard()
            }
            AppPrefs.Looks.SELECTED_COLOR -> {
                refreshSelectedColorSummary()
            }
        }
    }

    private fun refreshSelectedColorSummary() {
        val ctx = context ?: return
        val pref = findPreference<Preference>("looks__selected_color") ?: return
        val colorKey = AppPrefs.defaultInstance().looks.selectedColor
        val label = runCatching {
            val cfg = Config.get(ctx)
            val keys = cfg.colorKeys
            val names = cfg.getColorNames(keys)
            val idx = keys.indexOf(colorKey)
            if (idx >= 0) names?.getOrNull(idx)?.takeIf { it.isNotBlank() } else null
        }.getOrNull()
        pref.summary = label ?: getString(R.string.looks__selected_color_summary)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            "looks__selected_color" -> {
                ColorPickerDialog(requireContext()).apply {
                    onDismiss = { refreshSelectedColorSummary() }
                }.show()
                true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }
}
