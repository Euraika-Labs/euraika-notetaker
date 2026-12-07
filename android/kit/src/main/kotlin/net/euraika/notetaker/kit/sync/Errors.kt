package net.euraika.notetaker.kit.sync

/**
 * Everything sync can fail with (SyncError in Transport.swift). Messages to people are made from these by the engine,
 * never shown raw. No stack traces: they are expected outcomes, and the singletons are shared.
 */
sealed class SyncError(message: String) : Exception(message, null, false, false) {
    data object Closed : SyncError("closed")
    data object Timeout : SyncError("timeout")
    data object BadMessage : SyncError("badMessage")
    data object NotConnected : SyncError("notConnected")
    data object NotPaired : SyncError("notPaired")
    /** the OS won't let Euraika-Notetaker use the local network */
    data object LocalNetworkDenied : SyncError("localNetworkDenied")
    /** the desktop answered `{type: "error", body: {code}}` */
    data class Remote(val code: String) : SyncError("remote($code)")
    /** the desktop closed the handshake or it didn't verify: it doesn't know this phone's key (any more) */
    data object Unrecognised : SyncError("unrecognised")
    /** the computer's audio is a kind this phone can't play */
    data object UnplayableAudio : SyncError("unplayableAudio")
}

/** Why pairing didn't work, in terms the pairing screen can say plainly (PairingError in Pairing.swift). */
sealed class PairingError(message: String) : Exception(message, null, false, false) {
    /** the code was wrong */
    data object WrongCode : PairingError("wrongCode")
    /** pairing isn't open on the computer (or the code ran out) */
    data object Expired : PairingError("expired")
    /** too many wrong codes: the computer shows a new one, or says to start again */
    data object TooMany : PairingError("tooMany")
    /** the computer couldn't be reached or broke off */
    data object Unreachable : PairingError("unreachable")
}
