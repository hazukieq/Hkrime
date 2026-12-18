package com.hazukieq.hkrime.settings.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.settings.components.ResetAssetsDialog
import com.hazukieq.hkrime.settings.tunePreferenceList
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.createLoadingDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

class ConfFragment :
    PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener,
    CoroutineScope by MainScope() {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.conf_preference)
        setHasOptionsMenu(true)
    }

    override fun onResume() {
        super.onResume()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val prefs = AppPrefs.defaultInstance()
        prefs.sync()
        if (key == AppPrefs.Configuration.USER_DATA_DIR) {
            val newDir = prefs.conf.userDataDir.trim()
            if (newDir.isNotEmpty()) {
                prefs.conf.sharedDataDir = newDir
                val ctx = context ?: return
                val progressDialog = createLoadingDialog(ctx, R.string.deploy_progress).also { it.show() }
                launch {
                    try {
                        HkrimeUtils.deploy(ctx.applicationContext, full = false)
                        Trime.getServiceOrNull()?.initKeyboard()
                    } catch (ex: Exception) {
                        Timber.e(ex, "Deploy after user_data_dir change failed")
                    } finally {
                        progressDialog.dismiss()
                    }
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            "conf__synchronize" -> {
                val ctx = requireContext()
                val progressDialog = createLoadingDialog(ctx, R.string.sync_progress).also { it.show() }
                launch {
                    try {
                        val ok = HkrimeUtils.sync(ctx.applicationContext)
                        Trime.getServiceOrNull()?.initKeyboard()
                        ToastUtils.showShort(if (ok) "词库同步完成" else "词库同步失败")
                    } catch (ex: Exception) {
                        Timber.e(ex, "Sync Exception")
                        ToastUtils.showShort("词库同步失败")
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
