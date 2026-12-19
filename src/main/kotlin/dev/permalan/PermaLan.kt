package dev.permalan

import dev.permalan.util.Hashing
import org.slf4j.LoggerFactory
import java.util.function.Supplier

object PermaLan {
    const val MOD_ID = "permalan"
    val LOG = LoggerFactory.getLogger("PermaLAN")

    val CLIENT_ONLY_MODS = setOf(
        // Network/performance mods that are optional on each side (never required by the world).
        "krypton", "hopline",
        "sodium", "iris", "embeddium", "oculus", "rubidium", "modmenu",
        "xaerominimap", "xaerominimapfair", "xaeroworldmap", "journeymap",
        "betterf3", "entityculling", "immediatelyfast", "lambdynlights",
        "dynamiclights", "continuity", "indium", "reeses-sodium-options",
        "sodium-extra", "controlling", "mousetweaks", "appleskin", "jade",
        "wthit", "emi", "jei", "rei", "roughlyenoughitems", "skinlayers3d",
        "notenoughanimations", "fpsreducer", "cullleaves", "zoomify",
        "ok_zoomer", "shulkerboxtooltip", "inventoryprofilesnext",
        "itemscroller", "tweakeroo", "minihud", "litematica", "malilib",
        "worldedit-cui", "replaymod", "voicechat",
        // Menu mods (their packets are optional; a guest without them can still join).
        "dreamsmenu"
    )

    @JvmStatic
    var modListProvider: () -> List<String> = { emptyList() }

    @JvmField
    var nestedModIdsProvider: () -> Set<String> = { emptySet() }

    @JvmStatic
    fun setModList(supplier: Supplier<List<String>>) {
        modListProvider = { supplier.get() }
    }

    fun nestedModIds(): Set<String> = try {
        nestedModIdsProvider()
    } catch (e: Exception) {
        emptySet()
    }

    /** This mod's own version (from the loader), e.g. "1.0.1"; "?" if unknown. */
    @JvmField
    var versionProvider: () -> String? = { null }

    fun modVersion(): String = try {
        versionProvider() ?: modListProvider().firstOrNull { it.substringBefore('@') == MOD_ID }?.substringAfter('@') ?: "?"
    } catch (_: Exception) {
        "?"
    }

    fun worldModList(): List<String> = modListProvider().filter { entry ->
        val id = entry.substringBefore('@')
        id != "java" && id !in CLIENT_ONLY_MODS
    }

    fun init(platform: String) {
        LOG.info("PermaLAN init on {}", platform)
        // Hopline (required, separate mod) runs the network side; PermaLAN adds permalan1: invites and permanent worlds.
        dev.hopline.invite.InviteSchemes.register(dev.permalan.client.ServerListBridge)
        dev.hopline.HoplineHooks.inviteHandledElsewhere = { server -> dev.permalan.client.PermaLanClient.isPermanentWorld(server) }
        // Identities, player passwords and skins belong to Hopline. A permanent world uses its cloud id as the
        // auth domain and its cached settings for passwords; plain Hopline worlds keep Hopline's defaults.
        val hoplineAuthContext = dev.hopline.players.PlayerHooks.authContext
        val hoplineOnPlayerJoined = dev.hopline.players.PlayerHooks.onPlayerJoined
        dev.hopline.players.PlayerHooks.authContext = {
            val cloudId = dev.permalan.client.HostController.settingsContext().cloudId
            if (cloudId == null) {
                hoplineAuthContext()
            } else {
                dev.hopline.players.AuthContext(
                    cloudId,
                    dev.permalan.world.WorldSettingsStore.readCache(
                        net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath(),
                        cloudId,
                    ).passwordsEnabled,
                )
            }
        }
        dev.hopline.players.PlayerHooks.onPlayerJoined = { player ->
            dev.permalan.client.GuestLink.onPlayerJoined(player)
            hoplineOnPlayerJoined(player)
        }
    }

    fun modsHash(): String {
        return Hashing.sha256Hex(modListProvider().sorted().joinToString("\n"))
    }
}
