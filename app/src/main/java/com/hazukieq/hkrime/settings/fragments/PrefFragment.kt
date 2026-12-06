package com.hazukieq.hkrime.settings.fragments

import android.os.Bundle
import android.view.View
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.symbol.SymbolRepository
import com.hazukieq.hkrime.settings.tunePreferenceList

class PrefFragment : PreferenceFragmentCompat() {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.prefs, rootKey)
        refreshSymbolTabsSummary()
    }

    override fun onResume() {
        super.onResume()
        refreshSymbolTabsSummary()
    }

    private fun refreshSymbolTabsSummary() {
        val pref = findPreference<Preference>("pref_symbol_tabs") ?: return
        runCatching {
            val ctx = context ?: return
            val prefs = AppPrefs.defaultInstance()
            val visible = SymbolRepository.loadCategories(
                context = ctx,
                userDataDir = prefs.conf.userDataDir,
                order = prefs.looks.symbolTabOrder,
                hidden = prefs.looks.symbolTabHidden,
                includeHidden = false,
            )
            if (visible.isNotEmpty()) {
                val preview = visible.take(4).joinToString(" · ") { it.title }
                val suffix = if (visible.size > 4) "…" else ""
                val next = "${visible.size} 项：$preview$suffix"
                if (pref.summary != next) pref.summary = next
            }
        }
    }
}
