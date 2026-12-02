package so.yogurt.android

import android.app.Application
import android.util.Log
import so.yogurt.android.app.AppContainer
import so.yogurt.android.app.AppModel
import so.yogurt.android.app.LockController
import so.yogurt.android.ui.note.ShareFiles

class YogurtApplication : Application() {
    /** The app's meetings and sync, made on the main thread at first use; null when the meetings file can't be opened. */
    val model: AppModel? by lazy {
        try {
            AppModel(AppContainer(this))
        } catch (e: Exception) {
            Log.e("Yogurt", "the meetings file didn't open", e)
            null
        }
    }

    val lock: LockController? by lazy { model?.let { LockController(it) } }

    override fun onCreate() {
        super.onCreate()
        // nothing can still be sharing an export from before this launch
        ShareFiles.clearOld(this, all = true)
    }
}
