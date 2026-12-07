package net.euraika.notetaker.kit.store

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivateFolderTest {
    private val day = 86_400_000L

    @Test fun pruningRemovesWhatWasNotUsedForAWhileAndKeepsTheRest() {
        val dir = Files.createTempDirectory("euraika-notetaker-privacy").toFile().resolve("audio")
        PrivateFolder.make(dir)
        PrivateFolder.make(dir) // again: safe at every launch
        val now = System.currentTimeMillis()
        val old = File(dir, "m1-them.m4a").apply { writeText("old"); setLastModified(now - 8 * day) }
        val fresh = File(dir, "m2-them.m4a").apply { writeText("fresh"); setLastModified(now - 6 * day) }
        PrivateFolder.prune(dir, unusedForMs = 7 * day, nowMs = now)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        // a folder that isn't there is nothing to do
        PrivateFolder.prune(File(dir, "nope"), unusedForMs = 1)
    }

    @Test fun touchingAFileKeepsIt() {
        val dir = Files.createTempDirectory("euraika-notetaker-privacy").toFile()
        val now = System.currentTimeMillis()
        val file = File(dir, "m1.m4a").apply { writeText("audio"); setLastModified(now - 8 * day) }
        PrivateFolder.touch(file, now)
        PrivateFolder.prune(dir, unusedForMs = 7 * day, nowMs = now)
        assertTrue(file.exists())
    }
}
