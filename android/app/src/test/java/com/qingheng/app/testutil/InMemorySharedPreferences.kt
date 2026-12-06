package com.qingheng.app.testutil

import android.content.SharedPreferences

/**
 * Minimal in-memory [SharedPreferences] for pure JVM tests.
 *
 * [failCommit] makes `commit()` return false without applying anything, which
 * is how persistence failures are exercised without an Android device.
 */
class InMemorySharedPreferences(
    var failCommit: Boolean = false,
) : SharedPreferences {
    private val data = linkedMapOf<String, Any?>()
    private val removeMarker = Any()

    override fun getAll(): MutableMap<String, *> = data.toMutableMap()

    override fun getString(key: String?, defValue: String?): String? =
        (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? MutableSet<String>) ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        (data[key] as? Boolean) ?: defValue

    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clearAll = false

        override fun putString(key: String?, value: String?) =
            apply { if (key != null) pending[key] = value }

        override fun putStringSet(key: String?, values: MutableSet<String>?) =
            apply { if (key != null) pending[key] = values }

        override fun putInt(key: String?, value: Int) =
            apply { if (key != null) pending[key] = value }

        override fun putLong(key: String?, value: Long) =
            apply { if (key != null) pending[key] = value }

        override fun putFloat(key: String?, value: Float) =
            apply { if (key != null) pending[key] = value }

        override fun putBoolean(key: String?, value: Boolean) =
            apply { if (key != null) pending[key] = value }

        override fun remove(key: String?) = apply { if (key != null) pending[key] = removeMarker }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            if (failCommit) return false
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) data.clear()
            pending.forEach { (key, value) ->
                if (value === removeMarker) data.remove(key) else data[key] = value
            }
        }
    }
}
