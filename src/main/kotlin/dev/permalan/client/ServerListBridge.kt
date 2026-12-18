package dev.permalan.client

import dev.permalan.compat.cursorToEnd
import dev.permalan.compat.show
import dev.permalan.compat.textFormatter
import dev.permalan.compat.mcVersionName
import dev.permalan.compat.mcProtocolVersion
import dev.permalan.compat.toastSink
import dev.permalan.PermaLan
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.invite.InviteCodec
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.world.ServerAppearance
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import net.minecraft.ChatFormatting
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.network.chat.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object ServerListBridge {
    private const val INVITE_VISIBLE_PREFIX = 10
    private const val PARTIAL_INVITE_MIN_LENGTH = 48
    private const val SETTINGS_CACHE_MILLIS = 60_000L

    private data class CachedWorldSettings(val settings: WorldSettings, val atMillis: Long)
    private val SETTINGS_CACHE = ConcurrentHashMap<String, CachedWorldSettings>()

    /** When true, invite fields show the full invite instead of masking its secret part. */
    @JvmStatic
    @Volatile
    var revealInvites: Boolean = false

    private val PING_EXECUTOR = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "PermaLAN-ServerList-Ping").apply { isDaemon = true }
    }

    @JvmStatic
    fun isPermaLan(ip: String?): Boolean = ip?.trim()?.startsWith(InviteCodec.PREFIX) == true

    @JvmStatic
    fun join(parent: Screen, data: ServerData) {
        val invite = InviteCodec.decode(data.ip)
        if (invite == null) {
            SystemToast.add(
                Minecraft.getInstance().toastSink,
                dev.permalan.compat.TOAST_PERIODIC,
                Component.translatable("permalan.serverlist.invalid_title"),
                Component.translatable("permalan.serverlist.invalid"),
            )
            return
        }
        Minecraft.getInstance().show(JoinPermaLanScreen(parent, invite))
    }

    /** World settings for the server list, cached per cloud id for 60 s. */
    private fun settingsFor(backend: StorageBackend, cloudId: String): WorldSettings {
        val now = System.currentTimeMillis()
        val cached = SETTINGS_CACHE[cloudId]
        if (cached != null) {
            val age = now - cached.atMillis
            if (age in 0 until SETTINGS_CACHE_MILLIS) return cached.settings
        }
        val fresh = WorldSettingsStore.read(backend, cloudId).first
        SETTINGS_CACHE[cloudId] = CachedWorldSettings(fresh, now)
        return fresh
    }

    @JvmStatic
    @JvmOverloads
    fun ping(data: ServerData, onCompleted: Runnable? = null) {
        val ip = data.ip
        PING_EXECUTOR.execute {
            var longStatus: Component = Component.translatable("permalan.serverlist.motd.error")
                .withStyle(ChatFormatting.RED)
            var shortStatus: Component = Component.literal("PermaLAN")
            var appearance: WorldSettings? = null
            var iconBytes: ByteArray? = null
            try {
                val invite = InviteCodec.decode(ip)
                if (invite != null) {
                    val label = when (invite.provider) {
                        "gscript" -> "Google Drive"
                        "dropbox" -> "Dropbox"
                        "s3" -> "S3"
                        else -> invite.provider
                    }
                    val account = PermaLanClient.store.addAccount(
                        invite.provider,
                        invite.appKey,
                        invite.refreshToken,
                        label,
                    )
                    PermaLanClient.store.rememberGuestWorld(invite.cloudId, account.id)
                    val backend = Backends.forWorld(account, invite.cloudId)
                    // The world may have been moved by another client since it was first opened.
                    runCatching { backend.recheckRedirect() }
                    appearance = try {
                        settingsFor(backend, invite.cloudId)
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Server list ping: could not read world settings: {}", e.javaClass.simpleName)
                        null
                    }
                    val leaseManager = LeaseManager(
                        backend,
                        "worlds/${invite.cloudId}/lease.json",
                        Holder("permalan-serverlist", "PermaLAN"),
                    )
                    when (val status = leaseManager.status()) {
                        is LeaseStatus.Alive -> {
                            val host = status.lease.holder?.name ?: "?"
                            longStatus = Component.translatable("permalan.serverlist.motd.hosting", host)
                                .withStyle(ChatFormatting.GREEN)
                            shortStatus = Component.translatable("permalan.serverlist.status.hosting", host)
                                .withStyle(ChatFormatting.GREEN)
                        }
                        is LeaseStatus.Handoff -> {
                            longStatus = Component.translatable("permalan.serverlist.motd.handoff")
                                .withStyle(ChatFormatting.YELLOW)
                            shortStatus = Component.translatable("permalan.serverlist.status.handoff")
                                .withStyle(ChatFormatting.YELLOW)
                        }
                        is LeaseStatus.Idle, LeaseStatus.Absent, is LeaseStatus.Expired -> {
                            longStatus = Component.translatable("permalan.serverlist.motd.idle")
                                .withStyle(ChatFormatting.GRAY)
                            shortStatus = Component.translatable("permalan.serverlist.status.idle")
                                .withStyle(ChatFormatting.GRAY)
                        }
                    }
                    val hash = appearance?.iconHash
                    if (hash != null) {
                        iconBytes = ServerAppearance.iconFor(
                            backend,
                            invite.cloudId,
                            hash,
                            Minecraft.getInstance().gameDirectory.toPath(),
                        )
                    }
                } else {
                    longStatus = Component.translatable("permalan.serverlist.motd.invalid")
                        .withStyle(ChatFormatting.RED)
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Server list ping failed: {}", e.javaClass.simpleName)
                longStatus = Component.translatable("permalan.serverlist.motd.error")
                    .withStyle(ChatFormatting.RED)
                shortStatus = Component.literal("PermaLAN")
                appearance = null
                iconBytes = null
            }
            val finalLongStatus = longStatus
            val finalShortStatus = shortStatus
            val finalAppearance = appearance
            val finalIconBytes = iconBytes
            Minecraft.getInstance().execute {
                val settings = finalAppearance
                if (settings != null && (settings.motdLine1.isNotBlank() || settings.motdLine2.isNotBlank())) {
                    data.motd = Component.empty()
                        .append(ServerAppearance.formatMotd(settings.motdLine1))
                        .append("\n")
                        .append(ServerAppearance.formatMotd(settings.motdLine2))
                    data.status = finalShortStatus
                    data.playerList = listOf(finalLongStatus)
                } else {
                    data.motd = finalLongStatus
                    data.status = Component.literal("PermaLAN")
                    data.playerList = emptyList()
                }
                if (settings != null) {
                    if (settings.iconHash == null) {
                        if (data.iconBytes != null) {
                            // null is how vanilla clears a server icon; 1.21.1's mappings just mark the parameter non-null.
                            @Suppress("TYPE_MISMATCH_BASED_ON_JAVA_ANNOTATIONS")
                            data.setIconBytes(null)
                        }
                    } else {
                        val valid = finalIconBytes?.let { dev.permalan.compat.validServerIcon(it) }
                        if (valid != null && !valid.contentEquals(data.iconBytes)) {
                            data.setIconBytes(valid)
                        }
                    }
                }
                data.version = Component.literal(mcVersionName())
                data.protocol = mcProtocolVersion()
                data.ping = 0L
                dev.permalan.compat.markPinged(data)
                onCompleted?.run()
            }
        }
    }

    @JvmStatic
    fun addToList(mc: Minecraft, inviteText: String, parent: net.minecraft.client.gui.screens.Screen? = null): Component {
        val invite = InviteCodec.decode(inviteText)
            ?: return Component.translatable("permalan.serverlist.invalid")
        val trimmed = inviteText.trim()
        // Reuse the open Multiplayer screen's list so the new entry shows up when going back to it.
        val list = (parent as? net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen)?.servers
            ?: ServerList(mc).also { it.load() }
        for (i in 0 until list.size()) {
            if (list.get(i).ip == trimmed) {
                return Component.translatable("permalan.serverlist.already", invite.name)
            }
        }
        list.add(dev.permalan.compat.otherServerData(invite.name, trimmed), false)
        list.save()
        return Component.translatable("permalan.serverlist.added", invite.name)
    }

    /**
     * A permanent world lives in the server list, not in Singleplayer: true when [levelId] is bound to a
     * cloud world whose account still exists (so a server entry can always be built for it).
     */
    @JvmStatic
    fun isPermanentWorld(levelId: String): Boolean = try {
        val store = PermaLanClient.store
        val binding = store.binding(levelId)
        binding?.cloudId != null && store.account(binding.accountId) != null
    } catch (e: Exception) {
        false
    }

    /**
     * Makes sure every permanent world of this PC has an entry in [list] (matched by cloud id, so an
     * entry added earlier from an invite counts). Returns how many entries were added; saves if any.
     */
    @JvmStatic
    fun ensurePermanentEntries(list: ServerList): Int {
        val store = PermaLanClient.store
        val known = try { store.knownRemoteWorlds() } catch (e: Exception) { return 0 }
        if (known.isEmpty()) return 0
        // Worlds the player removed from the list stay removed until they add an invite again.
        val present = HashSet<String>(store.hiddenFromServerList())
        for (i in 0 until list.size()) {
            val ip = list.get(i).ip
            if (isPermaLan(ip)) InviteCodec.decode(ip)?.let { present.add(it.cloudId) }
        }
        var added = 0
        for ((levelId, cloudId) in known) {
            if (cloudId in present) continue
            val name = dev.permalan.client.setup.prettyWorldName(levelId)
            val invite = store.inviteFor(levelId, name) ?: continue
            list.add(dev.permalan.compat.otherServerData(name, InviteCodec.encode(invite)), false)
            present.add(cloudId)
            added++
        }
        if (added > 0) list.save()
        return added
    }

    /** A PermaLAN entry the player deleted: remember it, so it is not added back on the next screen open. */
    @JvmStatic
    fun onEntryRemoved(data: ServerData) {
        if (!isPermaLan(data.ip)) return
        val invite = InviteCodec.decode(data.ip) ?: return
        runCatching { PermaLanClient.store.setHiddenFromServerList(invite.cloudId, true) }
            .onFailure { PermaLan.LOG.warn("Could not remember the removed server entry: {}", it.message) }
    }

    /** Adds the server entry for a world that has just become permanent (outside the Multiplayer screen). */
    @JvmStatic
    fun ensurePermanentEntries(mc: Minecraft): Int = try {
        ensurePermanentEntries(ServerList(mc).also { it.load() })
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not add permanent worlds to the server list: {}", e.message)
        0
    }

    /** Prepares a vanilla server-address box for invites (long, masked) and returns its Show/Hide button. */
    @JvmStatic
    fun setupInviteField(
        box: net.minecraft.client.gui.components.EditBox,
        original: String?,
    ): net.minecraft.client.gui.components.Button {
        box.setMaxLength(4096)
        // Vanilla fills the box BEFORE our hook, while the limit is still 128 characters, so a saved
        // invite arrives cut off ("incomplete invite"). Put the full saved value back.
        if (original != null && isPermaLan(original) && box.value != original) {
            box.value = original
        }
        // A prefilled invite is masked, so the player cannot see it is there: select it all, so typing
        // or pasting a new invite replaces it instead of being glued after it (= "invalid invite").
        if (isPermaLan(box.value)) {
            box.cursorToEnd()
            box.setHighlightPos(0)
        }
        box.textFormatter { visible, firstIndex ->
            net.minecraft.util.FormattedCharSequence.forward(
                maskedInvite(visible, firstIndex, box.value),
                net.minecraft.network.chat.Style.EMPTY,
            )
        }
        fun label() = Component.translatable(if (revealInvites) "permalan.serverlist.hide" else "permalan.serverlist.show")
        return net.minecraft.client.gui.components.Button.builder(label()) { btn ->
            revealInvites = !revealInvites
            btn.message = label()
        }
            .bounds(box.x + box.width + 4, box.y - (20 - box.height) / 2, 44, 20)
            .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("permalan.serverlist.reveal_tooltip")))
            .build()
    }

    /**
     * An invite pasted after leftover text in the box ("localhostpermalan1:...") is not seen as an
     * invite: it is not masked, and vanilla tries it as a host name and writes it to the log. Keep
     * only the invite. Called from the screens' update hooks, which run on every change of the box.
     */
    @JvmStatic
    fun stripBeforeInvite(box: net.minecraft.client.gui.components.EditBox) {
        val invite = InviteCodec.trimToInvite(box.value) ?: return
        box.value = invite
    }

    /**
     * Gives an invite entry the world's name when it was added with a generic one: menu mods (Dreams
     * Menu) name new entries after the "address", which for an invite is just "permalan1".
     */
    @JvmStatic
    fun nameInviteEntry(data: ServerData) {
        if (!isPermaLan(data.ip)) return
        // Adding an invite again brings back a world the player had removed from the list.
        InviteCodec.decode(data.ip)?.let { invite ->
            runCatching { PermaLanClient.store.setHiddenFromServerList(invite.cloudId, false) }
        }
        val rawName: String? = data.name // nullable on 1.21.1, non-null on newer mappings
        val name = rawName?.trim().orEmpty()
        val generic = name.isEmpty() ||
            name.equals(InviteCodec.PREFIX.trimEnd(':'), ignoreCase = true) ||
            name == net.minecraft.client.resources.language.I18n.get("selectServer.defaultName")
        if (!generic) return
        InviteCodec.decode(data.ip)?.name?.takeIf { it.isNotBlank() }?.let { data.name = it }
    }

    /** Keeps the "permalan1:" prefix visible and masks the secret part of an invite typed in a server field (unless the reveal toggle is on). */
    @JvmStatic
    fun maskedInvite(visible: String, firstIndex: Int, value: String): String {
        if (revealInvites) return visible
        val trimmed = value.trim()
        val whole = trimmed.startsWith(InviteCodec.PREFIX)
        // What is left of a partly deleted invite is still secret: no server address is this long
        // without a dot or a space.
        val partial = !whole && trimmed.length >= PARTIAL_INVITE_MIN_LENGTH && trimmed.none { it == '.' || it == ' ' }
        if (!whole && !partial) return visible
        val keep = if (whole) INVITE_VISIBLE_PREFIX else 0
        val sb = StringBuilder(visible.length)
        for (i in visible.indices) {
            sb.append(if (firstIndex + i < keep) visible[i] else '*')
        }
        return sb.toString()
    }
}
