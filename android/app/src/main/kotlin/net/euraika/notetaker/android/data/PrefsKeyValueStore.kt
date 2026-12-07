package net.euraika.notetaker.android.data

import android.content.Context
import android.content.SharedPreferences
import net.euraika.notetaker.kit.sync.KeyValueStore

/** The engine's small settings (the iPhone's UserDefaults) in SharedPreferences. */
class PrefsKeyValueStore(private val prefs: SharedPreferences) : KeyValueStore {
    constructor(context: Context, name: String = "euraika-notetaker.sync") :
        this(appPrefs(context, name, "yogurt.sync"))

    override fun get(key: String): String? = prefs.getString(key, null)

    override fun set(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}

private const val MIGRATED = "migrated"

/**
 * The app's preferences. The file's name changed with the app's: an existing one is copied once, so nothing set is lost.
 */
fun appPrefs(context: Context, name: String = "euraika-notetaker", legacy: String = "yogurt"): SharedPreferences {
    val app = context.applicationContext
    val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    val old = app.getSharedPreferences(legacy, Context.MODE_PRIVATE)
    if (!prefs.contains(MIGRATED) && old.all.isNotEmpty()) {
        val edit = prefs.edit()
        for ((key, value) in old.all) when (value) {
            is Boolean -> edit.putBoolean(key, value)
            is String -> edit.putString(key, value)
            else -> Unit
        }
        edit.putBoolean(MIGRATED, true).apply()
    }
    return prefs
}
