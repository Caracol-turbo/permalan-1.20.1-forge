package dev.permalan.config

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PermaLanStoreGuestTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `accountForCloud is null for an unknown cloud`() {
        val store = PermaLanStore(dir)
        assertNull(store.accountForCloud("unknown"))
    }

    @Test
    fun `rememberGuestWorld maps a cloud to a saved account`() {
        val store = PermaLanStore(dir)
        val acc = store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c1", acc.id)
        assertEquals(acc.id, store.accountForCloud("c1"))
    }

    @Test
    fun `rememberGuestWorld ignores a missing account`() {
        val store = PermaLanStore(dir)
        store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c2", "no-such-account")
        assertNull(store.accountForCloud("c2"))
    }

    @Test
    fun `guest world mapping persists across store instances`() {
        val store = PermaLanStore(dir)
        val acc = store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c1", acc.id)

        val reopened = PermaLanStore(dir)
        assertEquals(acc.id, reopened.accountForCloud("c1"))
    }
}
