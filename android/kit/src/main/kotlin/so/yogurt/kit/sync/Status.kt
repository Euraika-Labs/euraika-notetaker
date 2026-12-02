package so.yogurt.kit.sync

import kotlinx.serialization.Serializable

/**
 * Where the phone stands with its computer, shown at the top of Home at all times so a failed connection is never
 * silent. Times are epoch ms.
 */
sealed class ConnectionStatus {
    data object NotPaired : ConnectionStatus()

    /** paired, looking for the computer on this Wi-Fi */
    data object Searching : ConnectionStatus()
    data class Connecting(val name: String) : ConnectionStatus()

    /** syncing: how many meetings are still coming, null once up to date */
    data class Connected(val name: String, val syncing: Int?) : ConnectionStatus()
    data class Offline(val name: String, val lastSync: Long?) : ConnectionStatus()

    /** a sentence the person can act on, e.g. "This computer doesn't recognise this phone any more. Pair again." */
    data class Error(val message: String) : ConnectionStatus()

    fun label(nowMs: Long = System.currentTimeMillis(), strings: StatusStrings = StatusStrings.English): String = when (this) {
        // not a problem: the phone works on its own, a computer is optional
        NotPaired -> strings.onThisPhoneOnly
        Searching -> strings.lookingForComputer
        is Connecting -> strings.connectingTo(name)
        is Connected -> when (syncing) {
            null -> strings.connectedTo(name)
            else -> strings.syncing(syncing)
        }
        is Offline -> if (lastSync != null) strings.offlineLastSynced(relativeTime(lastSync, nowMs, strings)) else strings.offlineNeverSynced
        is Error -> message
    }

    /** The same, without the computer's name, for when the full one doesn't fit beside Home's buttons. */
    fun shortLabel(nowMs: Long = System.currentTimeMillis(), strings: StatusStrings = StatusStrings.English): String = when (this) {
        NotPaired -> label(nowMs, strings)
        Searching -> strings.looking
        is Connecting -> strings.connecting
        is Connected -> if (syncing == null) strings.syncedJustNow else label(nowMs, strings)
        is Offline -> if (lastSync != null) strings.offlineSynced(relativeTime(lastSync, nowMs, strings)) else strings.offlineNotSyncedYet
        is Error -> label(nowMs, strings)
    }

    /** Paired with a computer, whether or not it's reachable right now. */
    val isPaired: Boolean get() = this != NotPaired

    /** Home's pill is all about the computer, so a phone on its own shows none: only Settings mentions connecting. */
    val showsPill: Boolean get() = isPaired

    /** The paired computer's name, when the status knows it. */
    val computerName: String?
        get() = when (this) {
            is Connecting -> name
            is Connected -> name
            is Offline -> name
            else -> null
        }

    /** working on it: the pill shows a spinner */
    val isBusy: Boolean
        get() = when (this) {
            Searching, is Connecting -> true
            is Connected -> syncing != null
            else -> false
        }
}

/**
 * The status words. The app passes ones read from its string resources; [English] is the default and what tests read.
 */
interface StatusStrings {
    val onThisPhoneOnly: String
    val lookingForComputer: String
    fun connectingTo(name: String): String
    fun connectedTo(name: String): String
    /** 0: "Syncing…"; 1 has its own sentence; the rest are plural forms */
    fun syncing(n: Int): String
    fun offlineLastSynced(ago: String): String
    val offlineNeverSynced: String
    val looking: String
    val connecting: String
    val syncedJustNow: String
    fun offlineSynced(ago: String): String
    val offlineNotSyncedYet: String
    val justNow: String
    fun minutesAgo(n: Int): String
    fun hoursAgo(n: Int): String
    val yesterday: String
    fun daysAgo(n: Int): String

    object English : StatusStrings {
        override val onThisPhoneOnly = "On this phone only"
        override val lookingForComputer = "Looking for your computer…"
        override fun connectingTo(name: String) = "Connecting to $name…"
        override fun connectedTo(name: String) = "Connected to $name · Synced just now"
        override fun syncing(n: Int) = when (n) {
            0 -> "Syncing…"
            1 -> "Syncing 1 meeting…"
            else -> "Syncing $n meetings…"
        }
        override fun offlineLastSynced(ago: String) = "Not on the same Wi-Fi · last synced $ago"
        override val offlineNeverSynced = "Not on the same Wi-Fi · not synced yet"
        override val looking = "Looking…"
        override val connecting = "Connecting…"
        override val syncedJustNow = "Synced just now"
        override fun offlineSynced(ago: String) = "Offline · synced $ago"
        override val offlineNotSyncedYet = "Offline · not synced yet"
        override val justNow = "just now"
        override fun minutesAgo(n: Int) = "$n min ago"
        override fun hoursAgo(n: Int) = "$n h ago"
        override val yesterday = "yesterday"
        override fun daysAgo(n: Int) = "$n days ago"
    }
}

/** "just now", "5 min ago", "2 h ago", "yesterday", "3 days ago": short enough for the status pill. */
fun relativeTime(dateMs: Long, nowMs: Long = System.currentTimeMillis(), strings: StatusStrings = StatusStrings.English): String {
    val s = maxOf(0L, nowMs - dateMs) / 1000.0
    return when {
        s < 60 -> strings.justNow
        s < 3600 -> strings.minutesAgo((s / 60).toInt())
        s < 86400 -> strings.hoursAgo((s / 3600).toInt())
        s < 2 * 86400 -> strings.yesterday
        else -> strings.daysAgo((s / 86400).toInt())
    }
}

/** A computer running Yogurt seen on this Wi-Fi (the discovery agent's; kept here as the iPhone does). */
data class DiscoveredDesktop(
    val id: String,
    val name: String,
    /** its Phone settings are open and showing a code */
    val pairing: Boolean,
)

/** What `ask` covers; null asks across everything. */
@Serializable
data class AskScope(val folderId: String? = null, val meetingIds: List<String>? = null)

/** The computer's answer to `ask`, with the passages it was drawn from. */
@Serializable
data class RemoteAnswer(val answer: String, val sources: List<Source>) {
    @Serializable
    data class Source(
        /** the number the answer's [n] citations use for it (left out by an older desktop) */
        val n: Int? = null,
        val meetingId: String,
        val title: String,
        val atMs: Int? = null,
        val text: String,
    )
}
