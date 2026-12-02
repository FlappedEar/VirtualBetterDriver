package com.flappedear.vbd.coach.imagery

import com.flappedear.vbd.iracing.account.AccountStore
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MapKeyStoreTest {
    @TempDir
    lateinit var dir: File

    /** Reverses the bytes: enough to see that nothing is kept as typed. */
    private object Reverse : AccountStore.Protection {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    @Test
    fun `the key is kept sealed, read back, and forgotten`() {
        val file = File(dir, MapKeyStore.FileName)
        MapKeyStore(file, Reverse).save("  abc123  ")
        assertFalse("abc123" in file.readText(), "never kept as typed")
        assertEquals("abc123", MapKeyStore(file, Reverse).load())
        assertNull(MapKeyStore(file, protect = null).load(), "nothing without protection")
        MapKeyStore(file, Reverse).delete()
        assertNull(MapKeyStore(file, Reverse).load())
    }
}
