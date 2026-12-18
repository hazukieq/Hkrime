package com.hazukieq.hkrime.settings.fragments

import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.settings.components.ResetAssetsDialog
import com.hazukieq.hkrime.settings.tunePreferenceList
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.createLoadingDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import timber.log.Timber

class ConfFragment : PreferenceFragmentCompat(), CoroutineScope by MainScope() {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.conf_preference)
        setHasOptionsMenu(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            "conf__synchronize" -> {
                val progressDialog = createLoadingDialog(requireContext(), R.string.sync_progress)
                launch {
                    try {
                        HkrimeUtils.sync(requireContext())
                    } catch (ex: Exception) {
                        Timber.e(ex, "Sync Exception")
                    } finally {
                        progressDialog.dismiss()
                    }
                }
                true
            }
            "conf__reset" -> {
                ResetAssetsDialog(requireContext()).show()
                true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }
}
