package com.hazukieq.hkrime.util

object ConfigGetter {

    @JvmStatic
    fun Map<String, *>.getInt(key: String, default: Int): Int {
        val o = this.getOrElse(key) { default }
        return o.toString().toInt()
    }

    @JvmStatic
    fun Map<String, *>.getDouble(key: String, default: Double): Double {
        val o = this.getOrElse(key) { default }
        return o.toString().toDouble()
    }

    @JvmStatic
    fun Map<String, *>.getString(key: String, default: String): String {
        val o = this.getOrElse(key) { default }
        return o.toString()
    }

    @JvmStatic
    fun Map<String, *>.getBoolean(key: String, default: Boolean): Boolean {
        val o = this.getOrElse(key) { default }
        return o.toString().toBooleanStrict()
    }
}
