package net.euraika.notetaker.kit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SodiumSmokeTest {
    @Test fun backendWorks() {
        assertEquals(64, JvmSodium.blake2b("abc".toByteArray()).size)
        assertNotNull(JvmSodium.ristrettoFromHash(JvmSodium.sha512("x".toByteArray())))
    }
}
