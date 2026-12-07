package com.hazukieq.hkrime.util

import android.content.Context
import android.content.SharedPreferences
import android.preference.PreferenceManager


class SpvalueStorage private constructor(context: Context) {
    init {
        sp = PreferenceManager.getDefaultSharedPreferences(context)
        editor = sp.edit()
    }

    fun getBooleanValue(key: String?, bool: Boolean): Boolean {
        return sp.getBoolean(key, bool)
    }

    fun setBooleanValue(key: String?, bool: Boolean) {
        editor.putBoolean(key, bool)
        editor.commit()
    }

    companion object {
        private lateinit var sp: SharedPreferences
        private lateinit var editor: SharedPreferences.Editor
        private var instance: SpvalueStorage? = null
        fun getInstance(context: Context): SpvalueStorage? {
            if (instance == null) {
                instance = SpvalueStorage(context)
            }
            return instance
        }
    }
}