package net.euraika.notetaker.android.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.euraika.notetaker.android.AndroidSodium
import net.euraika.notetaker.android.data.AndroidPathWatcher
import net.euraika.notetaker.android.data.AndroidSqlDatabase
import net.euraika.notetaker.android.data.PrefsKeyValueStore
import net.euraika.notetaker.kit.sync.LiveNetwork
import net.euraika.notetaker.kit.sync.SyncConfig
import net.euraika.notetaker.kit.sync.SyncEngine
import net.euraika.notetaker.android.sync.KeystoreVault
import net.euraika.notetaker.android.sync.NsdBrowser
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.sync.DesktopBrowser
import net.euraika.notetaker.kit.sync.PairingVault
import net.euraika.notetaker.kit.sync.SyncEngineApi
import java.io.File
import java.util.concurrent.Executors

/**
 * One meetings file: the Store the main thread writes to (as the iPhone's main actor does), and a second connection on
 * a thread of its own for reads that can take a while (a long transcript, a search), so scrolling never waits.
 */
class Library(context: Context, dbName: String, val folder: File) {
    val store: Store
    private val readerDb by lazy { Store(AndroidSqlDatabase.open(context.applicationContext.getDatabasePath(dbName)), folder) }
    private val readThread = Executors.newSingleThreadExecutor { r -> Thread(r, "euraika-notetaker-reader").apply { isDaemon = true } }
        .asCoroutineDispatcher()

    init {
        folder.mkdirs()
        store = Store(AndroidSqlDatabase.open(context.applicationContext.getDatabasePath(dbName)), folder).also { s ->
            s.log = { Log.i("Euraika-Notetaker", it) }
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
 * [net.euraika.notetaker.android.EuraikaNotetakerApplication]. The Store is created here (and nowhere else) on the main thread.
 */
class AppContainer(val context: Context) {
    val library = Library(context, DB_NAME, meetingsFolder(context))
    val store: Store get() = library.store
    val vault = KeystoreVault(context)
    val browser = NsdBrowser(context)
    val sync: SyncEngineApi = createSyncEngine(context, store, vault, browser)

    /** DEBUG only: "Try with sample meetings", in a file of their own so they never mix with real ones. */
    val samples: Library? by lazy {
        if (!isDebuggable(context)) null else Library(context, "samples.db", context.filesDir.resolve("Euraika-Notetaker samples"))
    }

    companion object {
        const val DB_NAME = "euraika-notetaker.db"
        private const val LEGACY_DB_NAME = "yogurt.db"

        /**
         * The folder the meetings live in, and the database beside it. They were named Yogurt and yogurt.db before
         * the rename: an existing pair is renamed once, the database with its write-ahead files.
         */
        private fun meetingsFolder(context: Context): File {
            val folder = context.filesDir.resolve("Euraika-Notetaker")
            val legacy = context.filesDir.resolve("Yogurt")
            if (!folder.exists() && legacy.exists()) legacy.renameTo(folder)
            val db = context.getDatabasePath(DB_NAME)
            val old = context.getDatabasePath(LEGACY_DB_NAME)
            if (!db.exists() && old.exists()) for (suffix in listOf("", "-wal", "-shm")) {
                val from = File(old.path + suffix)
                if (from.exists()) from.renameTo(File(db.path + suffix))
            }
            return folder
        }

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
                    audioFolder = app.cacheDir.resolve("Euraika-Notetaker audio"),
                    appVersion = version,
                    phoneName = phoneName(app),
                ),
                log = { Log.i("EuraikaNotetakerSync", it) },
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
