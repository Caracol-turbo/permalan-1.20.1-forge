package dev.permalan.client

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModConflictsTest {

    @Test
    fun `empty set reports no conflicts`() {
        assertTrue(ModConflicts.lanManagers(emptySet()).isEmpty())
        assertTrue(ModConflicts.crashPairs(emptySet()).isEmpty())
    }

    @Test
    fun `e4mc with krypton is a crash pair`() {
        assertEquals(listOf("e4mc + Krypton"), ModConflicts.crashPairs(setOf("e4mc", "krypton")))
    }

    @Test
    fun `e4mc with customlan is a crash pair and Custom LAN is a manager`() {
        val ids = setOf("e4mc", "customlan")
        assertEquals(listOf("e4mc + Custom LAN"), ModConflicts.crashPairs(ids))
        assertEquals(listOf("Custom LAN"), ModConflicts.lanManagers(ids))
    }

    @Test
    fun `krypton alone is not a crash pair`() {
        assertTrue(ModConflicts.crashPairs(setOf("krypton")).isEmpty())
    }

    @Test
    fun `lan managers follow the source map order`() {
        val ids = setOf("world-host", "essential-container", "mcwifipnp")
        assertEquals(
            listOf("LAN World Plug-n-Play", "World Host", "Essential"),
            ModConflicts.lanManagers(ids),
        )
    }
}
