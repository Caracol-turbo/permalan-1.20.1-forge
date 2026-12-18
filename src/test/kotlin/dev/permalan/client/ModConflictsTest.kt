package dev.permalan.client

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModConflictsTest {

    @Test
    fun `empty set reports no conflicts`() {
        assertTrue(ModConflicts.lanManagers(emptySet()).isEmpty())
    }

    @Test
    fun `customlan is a manager`() {
        assertEquals(listOf("Custom LAN"), ModConflicts.lanManagers(setOf("customlan")))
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
