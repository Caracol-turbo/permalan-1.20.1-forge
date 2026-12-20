package dev.permalan.mods

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.host.ModList
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModCheckTest {

    @TempDir
    lateinit var tmp: Path

    private fun keyOf(component: Component): String =
        (component.contents as TranslatableContents).key

    private fun argOf(component: Component): String =
        (component.contents as TranslatableContents).args.filterIsInstance<String>().first()

    @Test
    fun `normalize drops fabric sub-modules and platform ids but keeps fabric-api`() {
        val input = listOf(
            "java@17",
            "minecraft@1.21.1",
            "fabricloader@0.16.10",
            "mixinextras@0.3.5",
            "neoforge@21.1.0",
            "fabric-rendering-v1@3.0.0",
            "fabric-api-base@0.4.0",
            "fabric-api@0.100.0+1.21.1",
            "fabric-language-kotlin@1.11.0+kotlin.2.0.0",
            "toms_storage@1.21-2.4.2",
        )
        val normalized = ModCheck.normalize(input)
        assertEquals(
            listOf(
                "fabric-api@0.100.0+1.21.1",
                "fabric-language-kotlin@1.11.0+kotlin.2.0.0",
                "toms_storage@1.21-2.4.2",
            ),
            normalized,
        )
    }

    @Test
    fun `forJoin missing mod is a block`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2", "fabric-api@0.100.0"),
            local = listOf("fabric-api@0.100.0", "fabric-rendering-v1@3.0.0"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.join_block.title", keyOf(block.title))
        assertEquals("permalan.mods.join_block.missing", keyOf(block.lines[0]))
        assertTrue(argOf(block.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.join_block.hint", keyOf(block.lines[1]))
    }

    @Test
    fun `forJoin changed version is a warning`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.5.0"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals("permalan.mods.warn.changed", keyOf(warn.lines[0]))
        assertTrue(argOf(warn.lines[0]).contains("toms_storage"))
        assertTrue(argOf(warn.lines[0]).contains("1.21-2.4.2"))
        assertTrue(argOf(warn.lines[0]).contains("1.21-2.5.0"))
        assertEquals("permalan.mods.warn.changed_hint", keyOf(warn.lines[1]))
    }

    @Test
    fun `forJoin extra mods only is ok`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.4.2", "create@0.5.1"),
        )
        assertEquals(ModVerdict.Ok, verdict)
    }

    @Test
    fun `forHost extra mod is a warning`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("create@0.5.1"),
            local = listOf("create@0.5.1", "toms_storage@1.21-2.4.2"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals("permalan.mods.warn.extra", keyOf(warn.lines[0]))
        assertTrue(argOf(warn.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.warn.extra_hint", keyOf(warn.lines[1]))
    }

    @Test
    fun `forHost missing and extra is a block`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("create@0.5.1"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.host_block.title", keyOf(block.title))
        assertEquals("permalan.mods.host_block.missing", keyOf(block.lines[0]))
        assertTrue(argOf(block.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.host_block.hint", keyOf(block.lines[1]))
        assertEquals(listOf("toms_storage"), block.missingIds)
    }

    @Test
    fun `forJoin block leaves missing ids empty`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = emptyList(),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertTrue(block.missingIds.isEmpty())
    }

    @Test
    fun `removeFromCloud drops mods and nested entries`() {
        val backend = LocalFolderBackend(tmp, 10L shl 20)
        val cloudId = "world-remove"
        val path = "worlds/$cloudId/mods.json"
        val initial = ModList.toJson(listOf("a@1", "toms_storage@2"), setOf("cloth"))
        assertIs<dev.permalan.cloud.CasResult.Ok>(backend.writeIfMatch(path, initial, null))

        ModCheck.removeFromCloud(backend, cloudId, setOf("toms_storage"))

        val cur = backend.readSmall(path)!!
        assertEquals(listOf("a@1"), ModList.fromJson(cur.bytes))
        assertEquals(setOf("cloth"), ModList.nestedFromJson(cur.bytes))
    }

    @Test
    fun `removeFromCloud drops nested id and is a no-op when absent`() {
        val backend = LocalFolderBackend(tmp, 10L shl 20)
        val cloudId = "world-remove-nested"
        val path = "worlds/$cloudId/mods.json"
        val initial = ModList.toJson(listOf("a@1"), setOf("cloth", "toms_storage"))
        backend.writeIfMatch(path, initial, null)

        ModCheck.removeFromCloud(backend, cloudId, setOf("toms_storage"))
        val cur = backend.readSmall(path)!!
        assertEquals(listOf("a@1"), ModList.fromJson(cur.bytes))
        assertEquals(setOf("cloth"), ModList.nestedFromJson(cur.bytes))

        ModCheck.removeFromCloud(backend, "missing-world", setOf("a"))
    }

    @Test
    fun `forHost changed and extra is one warning with both groups`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.5.0", "create@0.5.1"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals(
            listOf(
                "permalan.mods.warn.changed",
                "permalan.mods.warn.changed_hint",
                "permalan.mods.warn.extra",
                "permalan.mods.warn.extra_hint",
            ),
            warn.lines.map(::keyOf),
        )
        assertTrue(argOf(warn.lines[0]).contains("toms_storage"))
        assertTrue(argOf(warn.lines[2]).contains("create 0.5.1"))
    }

    @Test
    fun `forJoin missing beats changed`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2", "create@0.5.1"),
            local = listOf("create@0.5.2"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.join_block.title", keyOf(block.title))
        assertEquals(2, block.lines.size)
    }

    @Test
    fun `forHost ignores hidden nested mods`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("create@0.5.1"),
            local = listOf("create@0.5.1", "toms_storage@2", "cloth-config@15"),
            hidden = setOf("cloth-config"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        val text = warn.lines
            .flatMap { (it.contents as TranslatableContents).args.filterIsInstance<String>() }
            .joinToString("\n")
        assertTrue(text.contains("toms_storage"))
        assertFalse(text.contains("cloth-config"))
    }

    @Test
    fun `missing cloud mods json is ok for join and host`() {
        val local = listOf("toms_storage@1.21-2.4.2")
        assertEquals(ModVerdict.Ok, ModCheck.forJoin(null, local))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(null, local))
    }

    @Test
    fun `client-only mods never warn on join, missing or extra (B56)`() {
        val clientOnly = setOf("xaerominimap", "voxelmap", "iris")
        val cloud = listOf("create@6.0", "xaerominimap@25.0", "voxelmap@1.0")
        val local = listOf("create@6.0", "iris@1.8")
        assertIs<ModVerdict.Ok>(ModCheck.forJoin(cloud, local, clientOnly))
        assertIs<ModVerdict.Ok>(ModCheck.forHost(cloud, local, clientOnly))
    }

    @Test
    fun `content mods still warn when client-only ones are hidden (B56)`() {
        val clientOnly = setOf("xaerominimap")
        val verdict = ModCheck.forJoin(listOf("create@6.0", "xaerominimap@25.0"), listOf("xaerominimap@25.0"), clientOnly)
        assertFalse(verdict is ModVerdict.Ok)
    }

    @Test
    fun `the built-in client-only list covers common minimaps (B56)`() {
        val ids = dev.permalan.PermaLan.clientOnlyModIds()
        assertTrue(listOf("xaerominimap", "xaeroworldmap", "journeymap", "voxelmap", "sodium", "iris", "modmenu").all { it in ids })
    }
}
