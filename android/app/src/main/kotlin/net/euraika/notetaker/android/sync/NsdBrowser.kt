package net.euraika.notetaker.android.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import net.euraika.notetaker.kit.sync.Advert
import net.euraika.notetaker.kit.sync.DesktopBrowser
import net.euraika.notetaker.kit.sync.Endpoint
import net.euraika.notetaker.kit.sync.FoundDesktop
import net.euraika.notetaker.kit.sync.desktops

/**
 * Finds computers running Euraika-Notetaker with Android's NSD (mDNS `_notetaker._tcp`, the same adverts the iPhone browses).
 * Services are resolved one at a time (older Androids allow only one resolve in flight) and every resolved advert
 * goes through [desktops], which merges adverts per computer id. Updates arrive on the main thread.
 */
class NsdBrowser(context: Context) : DesktopBrowser {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var lock: WifiManager.MulticastLock? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private var update: ((List<FoundDesktop>) -> Unit)? = null

    // service name → its resolved advert
    private val adverts = LinkedHashMap<String, Advert>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override fun start(update: (List<FoundDesktop>) -> Unit) {
        stop()
        this.update = update
        lock = wifi?.createMulticastLock("euraika-notetaker-discovery")?.apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { main.post { publish() } }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { main.post { queue.addLast(info); next() } }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { if (adverts.remove(info.serviceName) != null) publish() }
            }
        }
        listener = l
        nsd.discoverServices("_notetaker._tcp", NsdManager.PROTOCOL_DNS_SD, l)
    }

    private fun next() {
        if (resolving || listener == null) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION") // registerServiceInfoCallback is API 34+; this works everywhere
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post {
                    resolving = false
                    // busy: try again shortly
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ queue.addLast(info); next() }, 300) else next()
                }
            }

            override fun onServiceResolved(r: NsdServiceInfo) {
                main.post {
                    resolving = false
                    @Suppress("DEPRECATION")
                    val host = r.host?.hostAddress
                    if (host != null && listener != null) {
                        val txt = r.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) ?: "" }
                        // IPv6 link-local addresses carry a %scope; Socket understands it as is
                        adverts[r.serviceName] = Advert(txt, Endpoint(host, r.port))
                        publish()
                    }
                    next()
                }
            }
        })
    }

    private fun publish() { update?.invoke(desktops(adverts.values.toList())) }

    override fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        update = null
        adverts.clear(); queue.clear(); resolving = false
        lock?.let { runCatching { it.release() } }
        lock = null
    }
}
