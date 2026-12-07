package net.euraika.notetaker.android.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import net.euraika.notetaker.kit.sync.Pairing
import net.euraika.notetaker.kit.sync.PairingVault

/**
 * The pairing (this phone's private key and the computer it trusts) in EncryptedSharedPreferences, whose key lives
 * in the Android Keystore. allowBackup is off for the app, so it never leaves the phone.
 */
class KeystoreVault(context: Context) : PairingVault {
    private val prefs: SharedPreferences by lazy {
        val key = MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context.applicationContext, "pairing", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun load(): Pairing? = runCatching { prefs.getString("pairing", null) }.getOrNull()?.let { Pairing.fromJson(it) }

    override fun save(pairing: Pairing) {
        check(prefs.edit().putString("pairing", pairing.toJson()).commit()) { "couldn't save the pairing" }
    }

    override fun delete() { prefs.edit().remove("pairing").commit() }
}
