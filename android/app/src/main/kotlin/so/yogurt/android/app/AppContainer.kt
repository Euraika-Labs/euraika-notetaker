package so.yogurt.android.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import so.yogurt.android.AndroidSodium
import so.yogurt.android.data.AndroidPathWatcher
import so.yogurt.android.data.AndroidSqlDatabase
import so.yogurt.android.data.PrefsKeyValueStore
import so.yogurt.kit.sync.LiveNetwork
import so.yogurt.kit.sync.SyncConfig
import so.yogurt.kit.sync.SyncEngine
import so.yogurt.android.sync.KeystoreVault
import so.yogurt.android.sync.NsdBrowser
import so.yogurt.kit.store.Store
import so.yogurt.kit.sync.DesktopBrowser
import so.yogurt.kit.sync.PairingVault
import so.yogurt.kit.sync.SyncEngineApi
import java.io.File
import java.util.concurrent.Executors

/**
 * One meetings file: the Store the main thread writes to (as the iPhone's main actor does), and a second connection on
 * a thread of its own for reads that can take a while (a long transcript, a search), so scrolling never waits.
 */
class Library(context: Context, dbName: String, val folder: File) {
    val store: Store
    private val readerDb by lazy { Store(AndroidSqlDatabase.open(context.applicationContext.getDatabasePath(dbName)), folder) }
    private val readThread = Executors.newSingleThreadExecutor { r -> Thread(r, "yogurt-reader").apply { isDaemon = true } }
        .asCoroutineDispatcher()

    init {
        folder.mkdirs()
        store = Store(AndroidSqlDatabase.open(context.applicationContext.getDatabasePath(dbName)), folder).also { s ->
            s.log = { Log.i("Yogurt", it) }
        }
    }

    /** Reads on the reader's own connection and thread. The database is in WAL mode, so it sees every commit. */
    suspend fun <T> read(block: (Store) -> T): T = withContext(readThread) { block(readerDb) }

    /** Bytes of everything kept in the folder. Walks the files, so call it off the main thread. */
    fun spaceUsed(databaseFile: File?): Long =
        folder.walkTopDown().filter { it.isFile }.sumOf { it.length() } + (databaseFile?.length() ?: 0)
}

/**
 * What the app is made of: the meetings, the pairing vault, discovery and sync. Made once, on the main thread, by
 * [so.yogurt.android.YogurtApplication]. The Store is created here (and nowhere else) on the main thread.
 */
class AppContainer(val context: Context) {
    val library = Library(context, DB_NAME, context.filesDir.resolve("Yogurt"))
    val store: Store get() = library.store
    val vault = KeystoreVault(context)
    val browser = NsdBrowser(context)
    val sync: SyncEngineApi = createSyncEngine(context, store, vault, browser)

    /** DEBUG only: "Try with sample meetings", in a file of their own so they never mix with real ones. */
    val samples: Library? by lazy {
        if (!isDebuggable(context)) null else Library(context, "samples.db", context.filesDir.resolve("Yogurt samples"))
    }

    companion object {
        const val DB_NAME = "yogurt.db"

        /**
         * The one place the sync engine is made: the real SyncEngine over Wi-Fi (NSD + Noise), confined to the main
         * thread like the iPhone's main actor. MainActivity drives it with setForeground on start and stop.
         */
        fun createSyncEngine(context: Context, store: Store, vault: PairingVault, browser: DesktopBrowser): SyncEngineApi {
            val app = context.applicationContext
            val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "0"
            return SyncEngine(
                store = store,
                vault = vault,
                network = LiveNetwork(AndroidSodium, browser, AndroidPathWatcher(app)),
                sodium = AndroidSodium,
                prefs = PrefsKeyValueStore(app),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                config = SyncConfig(
                    audioFolder = app.cacheDir.resolve("Yogurt audio"),
                    appVersion = version,
                    phoneName = phoneName(app),
                ),
                log = { Log.i("YogurtSync", it) },
            )
        }

        /** The name the person gave the phone (Settings → About), else its model, as the computer lists it. */
        fun phoneName(context: Context): String =
            runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: Build.MODEL.takeIf { it.isNotBlank() }
                ?: "Android phone"

        fun isDebuggable(context: Context): Boolean =
            (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
}
