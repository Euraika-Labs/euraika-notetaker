package net.euraika.notetaker.kit.sync

import kotlin.coroutines.cancellation.CancellationException

/** A computer running Euraika-Notetaker, as discovery sees it (DiscoveredDesktop in Status.swift). */
data class DiscoveredDesktop(
    val id: String,
    /** empty until pairing tells it: adverts carry no name */
    val name: String,
    /** its Phone settings are open and showing a code */
    val pairing: Boolean,
)

/**
 * A computer seen on the network, with every place an advert for its id said to reach it: one per network
 * interface, and maybe a fake one from someone else on the Wi-Fi, so each is tried in turn.
 */
data class FoundDesktop(val desktop: DiscoveredDesktop, val endpoints: List<Endpoint>) {
    constructor(desktop: DiscoveredDesktop, endpoint: Endpoint) : this(desktop, listOf(endpoint))
}

/** One resolved `_notetaker._tcp` service: its TXT record and where it listens. */
data class Advert(val txt: Map<String, String>, val endpoint: Endpoint)

/**
 * Bonjour/NSD `_notetaker._tcp`, TXT v=1, id, pairing=0|1 (app/src/main/companion/index.ts): one entry per computer id,
 * with every endpoint its adverts gave, in the order they came, sorted by id. The name stays empty until pairing
 * tells it (the screens show a plain label meanwhile).
 */
fun desktops(adverts: List<Advert>): List<FoundDesktop> {
    val out = ArrayList<FoundDesktop>()
    for ((txt, endpoint) in adverts) {
        val id = txt["id"]
        if (txt["v"] != "1" || id.isNullOrEmpty()) continue
        val pairing = txt["pairing"] == "1"
        val i = out.indexOfFirst { it.desktop.id == id }
        if (i >= 0) {
            val f = out[i]
            out[i] = f.copy(
                desktop = f.desktop.copy(pairing = f.desktop.pairing || pairing),
                endpoints = if (endpoint in f.endpoints) f.endpoints else f.endpoints + endpoint,
            )
        } else {
            out.add(FoundDesktop(DiscoveredDesktop(id, "", pairing), endpoint))
        }
    }
    return out.sortedBy { it.desktop.id }
}

/**
 * Tries [attempt] on each endpoint in turn and returns the first that works. A [soft] failure (a refused key, a
 * wrong code) is thrown only when every endpoint failed that way, so a fake advert for the same id can't make the
 * real computer look like it refused. A denied local network or a cancellation stops at once.
 */
suspend fun <E, T> eachEndpoint(endpoints: List<E>, soft: (Throwable) -> Boolean, attempt: suspend (E) -> T): T {
    val errors = ArrayList<Throwable>()
    for (e in endpoints) {
        try {
            return attempt(e)
        } catch (error: Throwable) {
            if (error == SyncError.LocalNetworkDenied || error is CancellationException) throw error
            errors.add(error)
        }
    }
    throw errors.firstOrNull { !soft(it) } ?: errors.firstOrNull() ?: SyncError.Closed
}

/**
 * Finds computers running Euraika-Notetaker. The app's one uses Android NSD (`_notetaker._tcp`) and feeds what it resolves
 * through [desktops]; tests hand in a fixed list. [start] replaces any earlier browse; `update` gets the whole list
 * each time it changes.
 */
interface DesktopBrowser {
    fun start(update: (List<FoundDesktop>) -> Unit)
    fun stop()
}
