package net.euraika.notetaker.kit.store

import java.io.File
import java.io.IOException

/**
 * Folders that hold copies of a meeting's audio. On Android the app's own files and cache folders are private to it
 * already (the iPhone sets file protection here), so this only makes the folder and keeps it tidy.
 */
object PrivateFolder {
    /** Creates the folder if it isn't there. Safe to call at every launch. */
    fun make(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("could not create ${dir.name}")
    }

    /** Removes what's in the folder that hasn't been written or used for this long. */
    fun prune(dir: File, unusedForMs: Long, nowMs: Long = System.currentTimeMillis()) {
        for (item in dir.listFiles() ?: return) {
            // lastModified is 0 when unknown: long unused
            if (nowMs - item.lastModified() > unusedForMs) item.deleteRecursively()
        }
    }

    /** Marks a file as just used, so [prune] keeps it. */
    fun touch(file: File, nowMs: Long = System.currentTimeMillis()) {
        file.setLastModified(nowMs)
    }
}
