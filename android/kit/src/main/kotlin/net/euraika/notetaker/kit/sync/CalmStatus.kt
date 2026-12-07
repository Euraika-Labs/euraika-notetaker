package net.euraika.notetaker.kit.sync

/**
 * What Home's pill shows, kept calm when the connection changes quickly: a sync that's over within a moment never
 * shows, a shown status stays at least a second, and the latest status is always shown in the end. Problems show at
 * once. Times (epoch ms) are passed in, so the pill's clock is the caller's.
 */
class CalmStatus(status: ConnectionStatus, nowMs: Long) {
    var shown: ConnectionStatus = status
        private set
    private var shownSince: Long = nowMs
    private var latest: ConnectionStatus = status

    /** when the latest run of busy statuses began */
    private var busySince: Long? = if (status.isBusy) nowMs else null

    /** The status changed. */
    fun update(status: ConnectionStatus, nowMs: Long) {
        if (status == latest) return
        if (status.isBusy && !latest.isBusy) busySince = nowMs
        if (!status.isBusy) busySince = null
        latest = status
        // a problem is something to act on, so it never waits
        if (status is ConnectionStatus.Error) { show(status, nowMs); return }
        settle(nowMs)
    }

    /** Shows the latest status if it may show by now; call again at [nextCheck]. */
    fun settle(nowMs: Long) {
        val due = due ?: return
        if (nowMs >= due) show(latest, nowMs)
    }

    /** When [settle] should run next, or null when the latest status is already shown. */
    val nextCheck: Long? get() = due

    private val due: Long?
        get() {
            if (latest == shown) return null
            var at = shownSince + MINIMUM_SHOWN_MS
            val since = busySince
            if (latest.isBusy && since != null) at = maxOf(at, since + BUSY_DELAY_MS)
            return at
        }

    private fun show(status: ConnectionStatus, nowMs: Long) {
        shown = status
        shownSince = nowMs
    }

    companion object {
        /** a busy status (looking, connecting, syncing) shows only once it has lasted this long */
        const val BUSY_DELAY_MS = 600L

        /** a shown status stays at least this long before the next one replaces it */
        const val MINIMUM_SHOWN_MS = 1000L
    }
}
