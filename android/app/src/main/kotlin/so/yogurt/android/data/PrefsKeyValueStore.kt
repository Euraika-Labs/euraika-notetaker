package so.yogurt.android.data

import android.content.Context
import android.content.SharedPreferences
import so.yogurt.kit.sync.KeyValueStore

/** The engine's small settings (the iPhone's UserDefaults) in SharedPreferences. */
class PrefsKeyValueStore(private val prefs: SharedPreferences) : KeyValueStore {
    constructor(context: Context, name: String = "yogurt.sync") :
        this(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun get(key: String): String? = prefs.getString(key, null)

    override fun set(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}
