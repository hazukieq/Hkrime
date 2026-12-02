package com.hazukieq.hkrime.setup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.hazukieq.hkrime.util.InputMethodUtils

enum class SetupPage {
    Storage, Enable, Select;

    fun isDone(context: Context): Boolean = when (this) {
        Storage -> hasStoragePermission(context)
        Enable -> InputMethodUtils.checkIsTrimeEnabled()
        Select -> InputMethodUtils.checkIsTrimeSelected()
    }

    companion object {
        fun hasStoragePermission(context: Context): Boolean = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED
            else -> true
        }

        fun hasUndonePage(context: Context): Boolean = values().any { !it.isDone(context) }

        fun hasUndonePage(): Boolean =
            !InputMethodUtils.checkIsTrimeEnabled() || !InputMethodUtils.checkIsTrimeSelected()
    }
}
