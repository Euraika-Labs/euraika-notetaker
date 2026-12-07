package net.euraika.notetaker.kit.sync

import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** SyncConfig in SyncEngine.swift. The app passes its folders; tests shorten the times. */
data class SyncConfig(
    /** the computer's audio fetched to play here (the app: cacheDir/"Euraika-Notetaker audio"); what isn't played for [keepAudioFor] is removed at launch */
    val audioFolder: File,
    val appVersion: String = "0",
    val phoneName: String = "Android phone",
    /** paired but no session for this long: the computer counts as not reachable */
    val offlineAfter: Duration = 10.seconds,
    /** before the first browse while not paired, so the pairing screen (which explains the permission) is up first */
    val firstBrowseDelay: Duration = 1500.milliseconds,
    val retryFrom: Duration = 1.seconds,
    val retryUpTo: Duration = 30.seconds,
    /** the desktop closes a session it hasn't heard from in 2 minutes */
    val keepalive: Duration = 30.seconds,
    val pullLimit: Int = 200,
    /** raw bytes per uploadAudio: base64 of 44000 bytes keeps each message under the 60000-byte chunking limit */
    val audioChunk: Int = 44000,
    val keepAudioFor: Duration = 7.days,
    /** a recording the computer didn't take waits this long before it's sent again, doubling each time */
    val uploadRetryFrom: Duration = 30.seconds,
    val uploadRetryUpTo: Duration = 600.seconds,
)

/** Where small settings are kept (UserDefaults on the iPhone). The app backs it with SharedPreferences. */
interface KeyValueStore {
    fun get(key: String): String?

    /** null removes it */
    fun set(key: String, value: String?)
}

/** For tests and previews. */
class MemoryKeyValueStore : KeyValueStore {
    private val values = HashMap<String, String>()
    @Synchronized override fun get(key: String): String? = values[key]
    @Synchronized override fun set(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

/** The sentences the engine puts in [ConnectionStatus.Error]. The app passes ones read from its string resources. */
interface SyncStrings {
    val unrecognised: String
    val localNetwork: String
    val updateNeeded: String
    fun syncFailed(name: String): String
    fun uploadFailed(name: String): String

    object English : SyncStrings {
        override val unrecognised = "This computer doesn't recognise this phone any more. Pair again."
        override val localNetwork = "Allow Euraika-Notetaker to use the local network in Settings to reach your computer."
        override val updateNeeded = "Update Euraika-Notetaker on your phone or computer so they can sync again."
        override fun syncFailed(name: String) = "Couldn't sync with $name just now. Trying again soon."
        override fun uploadFailed(name: String) = "Couldn't send a recording to $name. Trying again soon."
    }
}
