package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.crypto.Sodium
import java.net.SocketException
import kotlin.coroutines.CoroutineContext

/**
 * How the engine reaches the desktop (SyncNetwork in SyncEngine.swift). [LiveNetwork] is NSD + TCP; tests hand in a
 * stand-in desktop. Callbacks may come on any thread: the engine moves them onto its own.
 */
interface SyncNetwork {
    fun browse(update: (List<FoundDesktop>) -> Unit)
    fun stopBrowsing()

    /** called when the phone joins or switches networks */
    fun watchPath(changed: () -> Unit)

    /** called with true when Android refuses the local network, false once it works */
    fun watchLocalNetwork(denied: (Boolean) -> Unit)

    suspend fun pair(at: FoundDesktop, code: String, phoneName: String, phoneKey: ByteArray, phoneId: String): PairedDesktop

    /** handshake and hello; throws [SyncError.Unrecognised] when the desktop refuses this phone's key */
    suspend fun open(at: FoundDesktop, phone: KeyPair, desktopKey: ByteArray, appVersion: String): DesktopSession
}

/** Tells when the phone joins or switches networks (the app's one listens to ConnectivityManager). */
interface PathWatcher {
    /** [changed] may be called on any thread. */
    fun start(changed: () -> Unit)
    fun stop()
}

/** Tells when the OS refuses (true) or allows again (false) the local network. Optional: Android has no general signal. */
fun interface LocalNetworkWatcher {
    fun start(denied: (Boolean) -> Unit)
}

/**
 * The real network: [browser] finds computers, [connect] dials them (TCP through [SocketTransport] unless a test
 * hands in another), and sessions are Noise over that. No phone model is sent: today's desktop would show any value
 * as an iPhone, and without one it shows the phone's name.
 */
class LiveNetwork(
    private val sodium: Sodium,
    private val browser: DesktopBrowser,
    private val pathWatcher: PathWatcher? = null,
    private val localNetworkWatcher: LocalNetworkWatcher? = null,
    private val connect: suspend (Endpoint) -> Transport = { SocketTransport.connect(it) },
    /** runs each session's reader and writers */
    private val sessionContext: CoroutineContext = Dispatchers.Default,
) : SyncNetwork {
    override fun browse(update: (List<FoundDesktop>) -> Unit) = browser.start(update)
    override fun stopBrowsing() = browser.stop()

    override fun watchPath(changed: () -> Unit) {
        pathWatcher?.stop()
        pathWatcher?.start(changed)
    }

    override fun watchLocalNetwork(denied: (Boolean) -> Unit) {
        localNetworkWatcher?.start(denied)
    }

    /** A socket the OS refused for want of the local network permission (EPERM) says so; anything else goes on. */
    private suspend fun dial(endpoint: Endpoint): Transport =
        try {
            connect(endpoint)
        } catch (e: SocketException) {
            val m = e.message ?: ""
            if ("EPERM" in m || "Operation not permitted" in m) throw SyncError.LocalNetworkDenied
            throw e
        }

    override suspend fun pair(at: FoundDesktop, code: String, phoneName: String, phoneKey: ByteArray, phoneId: String): PairedDesktop =
        // busy: another phone is mid-exchange, or a wrong guess was just made; the desktop asks for a second's pause.
        // A code that didn't work at one endpoint may have gone to a fake advert: the others are tried too.
        eachEndpoint(at.endpoints, soft = { it == PairingError.Unreachable }) { endpoint ->
            for (attempt in 0 until 4) {
                val t = try {
                    dial(endpoint)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SyncError.LocalNetworkDenied) {
                    throw e
                } catch (e: Throwable) {
                    throw PairingError.Unreachable
                }
                try {
                    return@eachEndpoint pairExchange(sodium, t, code, phoneName, phoneKey, phoneId, phoneModel = null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SyncError.Remote) {
                    if (e.code != "busy" || attempt >= 3) throw PairingError.Unreachable
                } catch (e: PairingError) {
                    throw e
                } catch (e: Throwable) {
                    throw PairingError.Unreachable
                } finally {
                    t.close()
                }
                delay(1200)
            }
            throw PairingError.Unreachable
        }

    override suspend fun open(at: FoundDesktop, phone: KeyPair, desktopKey: ByteArray, appVersion: String): DesktopSession =
        // a refused key counts only if every endpoint refused it
        eachEndpoint(at.endpoints, soft = { it == SyncError.Unrecognised }) { endpoint ->
            val t = dial(endpoint)
            try {
                NoiseSession.open(sodium, t, phone, desktopKey, appVersion, phoneModel = null, context = sessionContext)
            } catch (e: Throwable) {
                t.close()
                throw e
            }
        }
}
