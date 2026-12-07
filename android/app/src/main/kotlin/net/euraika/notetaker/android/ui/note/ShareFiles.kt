package net.euraika.notetaker.android.ui.note

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import net.euraika.notetaker.android.R
import net.euraika.notetaker.kit.store.PrivateFolder
import net.euraika.notetaker.kit.text.ShareExport
import java.io.File
import java.util.UUID

/**
 * The files Share hands to Android's share sheet: written to the cache folder, each in a folder of its own so the file
 * keeps its plain name, and offered through a FileProvider (read access for the app that takes it, nothing else).
 * Cleared out ten minutes later, when Euraika-Notetaker goes to the background, and at launch.
 */
object ShareFiles {
    private const val KEEP_FOR_MS = 600_000L

    fun root(context: Context) = File(context.cacheDir, "Exports")

    fun write(context: Context, text: String, name: String): File {
        val f = File(freshFolder(context), name)
        f.writeText(text)
        return f
    }

    /** The recording's files as they are, under the meeting's name. */
    fun audio(context: Context, files: List<File>, name: String): List<File> {
        val folder = freshFolder(context)
        return files.mapIndexed { i, src ->
            val ext = src.extension.ifEmpty { "m4a" }
            val suffix = if (files.size > 1) " ${i + 1}" else ""
            File(folder, "$name$suffix.$ext").also { src.copyTo(it, overwrite = true) }
        }
    }

    /** Removes the exports older than ten minutes; at launch all of them, since no share sheet is open any more. */
    fun clearOld(context: Context, all: Boolean = false) {
        PrivateFolder.prune(root(context), if (all) -1 else KEEP_FOR_MS)
    }

    private fun freshFolder(context: Context): File {
        clearOld(context)
        val folder = File(root(context), UUID.randomUUID().toString())
        PrivateFolder.make(folder)
        return folder
    }

    /** Android's share sheet for these files: Drive, Gmail, Messages, Nearby Share… */
    fun present(context: Context, files: List<File>) {
        if (files.isEmpty()) return
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) })
        val type = when {
            files.all { it.extension == "md" } -> "text/markdown"
            files.all { it.extension in setOf("m4a", "wav", "mp3", "ogg", "opus", "webm", "flac", "aac", "caf") } -> "audio/*"
            else -> "*/*"
        }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.type = type
        send.clipData = ClipData.newUri(context.contentResolver, files[0].name, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    /** The words the files are written in, in the app's language. */
    fun labels(context: Context) = ShareExport.Labels(
        myNotes = context.getString(R.string.my_notes),
        transcript = context.getString(R.string.transcript),
        you = context.getString(R.string.you),
        them = context.getString(R.string.them),
        meeting = context.getString(R.string.meeting),
        with = { context.getString(R.string.with_names, it) },
        recordedWith = { context.getString(R.string.recorded_with, it) },
    )
}
