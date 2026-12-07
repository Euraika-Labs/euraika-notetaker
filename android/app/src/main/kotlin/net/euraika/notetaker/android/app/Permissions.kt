package net.euraika.notetaker.android.app

import android.Manifest
import net.euraika.notetaker.android.data.appPrefs
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import net.euraika.notetaker.android.R

/**
 * What Euraika-Notetaker asks Android for: the microphone to record, notifications to show that it is recording, and nearby
 * Wi-Fi devices (Android 13+) to find the computer.
 */
enum class Permission(val manifest: String, val title: Int) {
    Microphone(Manifest.permission.RECORD_AUDIO, R.string.mic_title),
    Notifications(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else "", R.string.notif_title),
    Nearby(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else "", R.string.nearby_title);

    enum class Access { On, Off, NotAsked }

    /** Not a runtime permission on this Android version: always on. */
    val needed: Boolean get() = manifest.isNotEmpty()

    fun access(context: Context): Access {
        if (!needed) return Access.On
        if (ContextCompat.checkSelfPermission(context, manifest) == PackageManager.PERMISSION_GRANTED) return Access.On
        val asked = appPrefs(context).getBoolean("asked:$name", false)
        if (!asked) return Access.NotAsked
        // asked before and Android won't show the prompt again: only Settings can turn it on
        val activity = context.findActivity()
        return if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, manifest)) Access.NotAsked else Access.Off
    }

    fun markAsked(context: Context) {
        appPrefs(context).edit().putBoolean("asked:$name", true).apply()
    }

    companion object {
        /** the ones the person sees in Settings and onboarding */
        val shown: List<Permission> get() = entries.filter { it.needed }

        /** Once turned off, only the Settings app can turn it back on. */
        fun openSettings(context: Context) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Asks for one permission; [done] gets whether it is on now. */
class PermissionAsker(private val launch: (String) -> Unit, private val context: Context) {
    fun request(p: Permission) {
        if (!p.needed) return
        p.markAsked(context)
        launch(p.manifest)
    }
}

@Composable
fun rememberPermissionAsker(done: (Boolean) -> Unit): PermissionAsker {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { done(it) }
    return remember(launcher) { PermissionAsker({ launcher.launch(it) }, context) }
}
