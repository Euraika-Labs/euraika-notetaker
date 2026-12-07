package net.euraika.notetaker.android

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import net.euraika.notetaker.android.ui.EuraikaNotetakerApp
import net.euraika.notetaker.android.ui.note.ShareFiles

/**
 * The one window. A FragmentActivity, since the screen lock's BiometricPrompt needs one. Sync runs only while Euraika-Notetaker is
 * on screen; coming back also finishes recordings a crash left behind and sends recordings the computer doesn't have.
 */
class MainActivity : FragmentActivity() {
    private val app get() = application as EuraikaNotetakerApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = app.model
        setContent { EuraikaNotetakerApp(model, app.lock, this) }
    }

    override fun onStart() {
        super.onStart()
        val model = app.model ?: return
        model.sync.setForeground(true)
        app.lock?.started(this)
        model.recordings.resume()
    }

    override fun onStop() {
        super.onStop()
        val model = app.model ?: return
        model.sync.setForeground(false)
        app.lock?.stopped()
        ShareFiles.clearOld(this)
    }
}
