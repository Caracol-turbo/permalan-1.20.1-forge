package dev.permalan

import kotlin.test.Test
import kotlin.test.assertEquals

class SmokeTest {
    @Test
    fun modIdIsPermalan() {
        assertEquals("permalan", PermaLan.MOD_ID)
    }
}
