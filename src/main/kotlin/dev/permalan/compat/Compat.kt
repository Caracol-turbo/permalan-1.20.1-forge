@file:JvmName("Compat")

package dev.permalan.compat

import com.mojang.authlib.GameProfile
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.commands.CommandSourceStack
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.players.UserWhiteListEntry
import net.minecraft.util.FormattedCharSequence
import java.nio.file.Path

/*
 * Every Minecraft API difference between the supported versions lives here, behind one stable
 * function. Callers never use `//?` version conditions for these topics.
 */

// ---------------------------------------------------------------- versions

fun mcVersionName(): String =
    //? if >=1.21.6 {
    /*SharedConstants.getCurrentVersion().name()
    *///?} else
    SharedConstants.getCurrentVersion().name

fun mcProtocolVersion(): Int =
    //? if >=1.21.6 {
    /*SharedConstants.getCurrentVersion().protocolVersion()
    *///?} else
    SharedConstants.getCurrentVersion().protocolVersion

// ---------------------------------------------------------------- GUI drawing

fun GuiGraphics.pushPose() {
    //? if >=1.21.6 {
    /*pose().pushMatrix()
    *///?} else
    pose().pushPose()
}

fun GuiGraphics.popPose() {
    //? if >=1.21.6 {
    /*pose().popMatrix()
    *///?} else
    pose().popPose()
}

fun GuiGraphics.translate(x: Float, y: Float) {
    //? if >=1.21.6 {
    /*pose().translate(x, y)
    *///?} else
    pose().translate(x, y, 0f)
}

/** Draws [regionW]x[regionH] texels at ([u],[v]) of a [texW]x[texH] texture into a [w]x[h] rectangle. */
fun GuiGraphics.blitTexture(
    id: ResourceLocation, x: Int, y: Int, u: Float, v: Float,
    w: Int, h: Int, regionW: Int, regionH: Int, texW: Int, texH: Int,
) {
    //? if >=26.4 {
    /*blit(net.minecraft.client.gui.GuiPipeline.TEXTURED, id, x, y, u, v, w, h, regionW, regionH, texW, texH)
    *///?} else if >=1.21.6 {
    /*blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, id, x, y, u, v, w, h, regionW, regionH, texW, texH)
    *///?} else if >=1.21.2 {
    /*blit(net.minecraft.client.renderer.RenderType::guiTextured, id, x, y, u, v, w, h, regionW, regionH, texW, texH)
    *///?} else
    blit(id, x, y, w, h, u, v, regionW, regionH, texW, texH)
}

fun GuiGraphics.tooltip(font: Font, text: Component, x: Int, y: Int) {
    //? if >=1.21.6 {
    /*setTooltipForNextFrame(font, text, x, y)
    *///?} else
    renderTooltip(font, text, x, y)
}

/** Multi-line text; give it a coloured component (`Component.copy().withColor(...)`): newer versions take no colour argument. */
fun MultiLineLabel.drawCentered(g: GuiGraphics, x: Int, y: Int, lineHeight: Int) {
    //? if >=1.21.11 {
    /*visitLines(net.minecraft.client.gui.TextAlignment.CENTER, x, y, lineHeight, g.textRenderer())
    *///?} else
    renderCentered(g, x, y, lineHeight, 0xFFFFFF)
}

fun MultiLineLabel.drawLeft(g: GuiGraphics, x: Int, y: Int, lineHeight: Int) {
    //? if >=1.21.11 {
    /*visitLines(net.minecraft.client.gui.TextAlignment.LEFT, x, y, lineHeight, g.textRenderer())
    *///?} else
    renderLeftAligned(g, x, y, lineHeight, 0xFFFFFF)
}

/** [text] with an RGB colour applied to its style (alpha is ignored). */
fun colored(text: Component, rgb: Int): Component =
    text.copy().withStyle { it.withColor(net.minecraft.network.chat.TextColor.fromRgb(rgb and 0xFFFFFF)) }

// ---------------------------------------------------------------- widgets

fun <T : Any> cycleBuilder(label: (T) -> Component, initial: T): CycleButton.Builder<T> =
    //? if >=1.21.11 {
    /*CycleButton.builder(label, initial)
    *///?} else
    CycleButton.builder(label).withInitialValue(initial)

fun EditBox.textFormatter(format: (String, Int) -> FormattedCharSequence) {
    //? if >=1.21.11 {
    /*addFormatter { text, index -> format(text, index) }
    *///?} else
    setFormatter { text, index -> format(text, index) }
}

// ---------------------------------------------------------------- client

/** The toast manager to pass to `SystemToast.add` (its type changed in 1.21.2, its owner in 26.2). */
val Minecraft.toastSink
    //? if >=26.2 {
    /*get() = gui.toastManager()
    *///?} else if >=1.21.2 {
    /*get() = toastManager
    *///?} else
    get() = toasts

/** A toast whose body wraps over several lines where the version supports it. */
fun Minecraft.longToast(id: ToastId, title: Component, body: Component) {
    //? if >=26.2 {
    /*net.minecraft.client.gui.components.toasts.SystemToast.add(toastSink, id, title, body)
    *///?} else
    toastSink.addToast(net.minecraft.client.gui.components.toasts.SystemToast.multiline(this, id, title, body))
}

/** Opens [screen] (or closes the current one); the screen moved to `Gui` in 26.2. */
fun Minecraft.show(screen: Screen?) {
    //? if >=26.2 {
    /*gui.setScreen(screen)
    *///?} else
    setScreen(screen)
}

val Minecraft.currentScreen: Screen?
    //? if >=26.2 {
    /*get() = gui.screen()
    *///?} else
    get() = screen

/** Adds a client-side line to the chat. */
fun Minecraft.chatMessage(text: Component) {
    //? if >=26.2 {
    /*gui.hud.getChat().addClientSystemMessage(text)
    *///?} else if >=26.1 {
    /*gui.chat.addClientSystemMessage(text)
    *///?} else
    gui.chat.addMessage(text)
}

/** The action-bar message above the hotbar. */
fun Minecraft.overlayMessage(text: Component, animate: Boolean) {
    //? if >=26.2 {
    /*gui.hud.setOverlayMessage(text, animate)
    *///?} else
    gui.setOverlayMessage(text, animate)
}

/** True while the player hid the HUD with F1. */
val Minecraft.hudHidden: Boolean
    //? if >=26.2 {
    /*get() = gui.hud.isHidden()
    *///?} else
    get() = options.hideGui

/** A tab bar spanning [width] with one button per tab. */
fun buildTabBar(
    tabManager: net.minecraft.client.gui.components.tabs.TabManager,
    width: Int,
    tabs: List<net.minecraft.client.gui.components.tabs.Tab>,
    titles: List<Component>,
): net.minecraft.client.gui.components.tabs.TabNavigationBar {
    //? if >=26.4 {
    /*val builder = net.minecraft.client.gui.components.tabs.MenuTabBar.builder(tabManager, width)
    tabs.forEachIndexed { i, tab -> builder.addTab(titles[i], tab) }
    val bar = builder.build()
    bar.arrangeElements(width)
    return bar
    *///?} else if >=26.2 {
    /*val bar = net.minecraft.client.gui.components.tabs.MenuTabBar.builder(tabManager, width).addTabs(*tabs.toTypedArray()).build()
    bar.arrangeElements(width)
    return bar
    *///?} else {
    val bar = net.minecraft.client.gui.components.tabs.TabNavigationBar.builder(tabManager, width).addTabs(*tabs.toTypedArray()).build()
    //? if >=26.1 {
    /*bar.updateWidth(width)
    *///?} else
    bar.setWidth(width)
    bar.arrangeElements()
    return bar
    //?}
}

/** Opens the integrated server to LAN on [port]. */
fun publishLan(server: IntegratedServer, gameType: net.minecraft.world.level.GameType, cheats: Boolean, port: Int): Boolean {
    //? if >=26.3 {
    /*server.setDefaultGameType(gameType)
    return server.publishServer(MinecraftServer.MultiplayerScope.LAN, cheats, port)
    *///?} else if >=26.2 {
    /*return server.publishServer(MinecraftServer.MultiplayerScope.LAN, gameType, cheats, port)
    *///?} else {
    return server.publishServer(gameType, cheats, port)
    //?}
}

/** Lets every player (not only the host) use commands. */
fun setCommandsForEveryone(server: MinecraftServer, allow: Boolean) {
    //? if >=26.3 {
    /*if (!server.isDedicatedServer) (server as IntegratedServer).setGuestCommandAccess(allow)
    *///?} else if >=1.20.5 {
    server.playerList.setAllowCommandsForAllPlayers(allow)
    //?} else
    /*server.playerList.setAllowCheatsForAllPlayers(allow)*/
}

/** Opens [url] in the system browser. */
fun openLink(url: String) {
    //? if >=26.3 {
    /*com.mojang.blaze3d.Blaze3D.openUri(java.net.URI.create(url))
    *///?} else if >=1.21.11 {
    /*net.minecraft.util.Util.getPlatform().openUri(url)
    *///?} else {
    net.minecraft.Util.getPlatform().openUri(url)
    //?}
}

/** Opens [dir] in the system file manager. */
fun openFolder(dir: java.io.File) {
    //? if >=26.3 {
    /*com.mojang.blaze3d.Blaze3D.openPath(dir.toPath())
    *///?} else if >=1.21.11 {
    /*net.minecraft.util.Util.getPlatform().openFile(dir)
    *///?} else {
    net.minecraft.Util.getPlatform().openFile(dir)
    //?}
}

/** Leaves the current world and shows [screen] afterwards. */
fun Minecraft.leaveWorld(screen: Screen) {
    //? if >=1.21.9 {
    /*level?.disconnect(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE)
    disconnect(screen, false)
    *///?} else if >=1.20.5 {
    level?.disconnect()
    disconnect(screen)
    //?} else {
    /*level?.disconnect()
    clearLevel(screen)
    *///?}
}

// ---------------------------------------------------------------- chat events

fun openUrlClick(url: String): ClickEvent =
    //? if >=1.21.5 {
    /*ClickEvent.OpenUrl(java.net.URI.create(url))
    *///?} else
    ClickEvent(ClickEvent.Action.OPEN_URL, url)

fun copyClick(text: String): ClickEvent =
    //? if >=1.21.5 {
    /*ClickEvent.CopyToClipboard(text)
    *///?} else
    ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text)

fun openFileClick(path: Path): ClickEvent =
    //? if >=1.21.5 {
    /*ClickEvent.OpenFile(path)
    *///?} else
    ClickEvent(ClickEvent.Action.OPEN_FILE, path.toString())

fun showTextHover(text: Component): HoverEvent =
    //? if >=1.21.5 {
    /*HoverEvent.ShowText(text)
    *///?} else
    HoverEvent(HoverEvent.Action.SHOW_TEXT, text)

/** The text a copy-to-clipboard click event copies, or null for any other event. */
fun copiedText(click: ClickEvent?): String? {
    if (click == null) return null
    //? if >=1.21.5 {
    /*return (click as? ClickEvent.CopyToClipboard)?.value()
    *///?} else
    return if (click.action == ClickEvent.Action.COPY_TO_CLIPBOARD) click.value else null
}

// ---------------------------------------------------------------- NBT

fun CompoundTag.compoundOrEmpty(key: String): CompoundTag =
    //? if >=1.21.5 {
    /*getCompoundOrEmpty(key)
    *///?} else
    getCompound(key)

fun CompoundTag.stringOr(key: String, default: String): String =
    //? if >=1.21.5 {
    /*getStringOr(key, default)
    *///?} else
    if (contains(key)) getString(key) else default

// ---------------------------------------------------------------- images

/** Pixel as packed ABGR (the in-memory NativeImage layout). */
fun NativeImage.pixelAbgr(x: Int, y: Int): Int =
    //? if >=1.21.2 {
    /*net.minecraft.util.ARGB.toABGR(getPixel(x, y))
    *///?} else
    getPixelRGBA(x, y)

fun NativeImage.setPixelAbgr(x: Int, y: Int, abgr: Int) {
    //? if >=1.21.2 {
    /*setPixelABGR(x, y, abgr)
    *///?} else
    setPixelRGBA(x, y, abgr)
}

// ---------------------------------------------------------------- server and players

/** How the whitelist and ownership checks identify a player (GameProfile before 1.21.9, NameAndId after). */
//? if >=1.21.9 {
/*typealias PlayerKey = net.minecraft.server.players.NameAndId
*///?} else
typealias PlayerKey = GameProfile

fun ServerPlayer.playerKey(): PlayerKey =
    //? if >=1.21.9 {
    /*nameAndId()
    *///?} else
    gameProfile

fun keyOf(profile: GameProfile): PlayerKey =
    //? if >=1.21.9 {
    /*net.minecraft.server.players.NameAndId(profile)
    *///?} else
    profile

fun offlineKey(name: String): PlayerKey =
    //? if >=1.21.9 {
    /*net.minecraft.server.players.NameAndId.createOffline(name)
    *///?} else if >=1.20.5 {
    net.minecraft.core.UUIDUtil.createOfflineProfile(name)
    //?} else
    /*GameProfile(net.minecraft.core.UUIDUtil.createOfflinePlayerUUID(name), name)*/

/** Looks a player up by name in the server's name cache (may contact Mojang in online mode). */
fun lookupKey(server: MinecraftServer, name: String): PlayerKey? =
    //? if >=1.21.9 {
    /*server.services().nameToIdCache().get(name).orElse(null)
    *///?} else
    server.profileCache?.get(name)?.orElse(null)

fun whitelistEntry(key: PlayerKey): UserWhiteListEntry = UserWhiteListEntry(key)

fun isOwner(server: MinecraftServer, player: ServerPlayer): Boolean = server.isSingleplayerOwner(player.playerKey())

/** Online mode on/off for name lookups (offline players resolve to offline UUIDs). */
fun setOnlineLookups(server: MinecraftServer, online: Boolean) {
    //? if >=1.21.9 {
    /*server.services().nameToIdCache().resolveOfflineUsers(!online)
    *///?} else
    net.minecraft.server.players.GameProfileCache.setUsesAuthentication(online)
}

fun setPvp(server: IntegratedServer, allowed: Boolean) {
    //? if >=1.21.9 {
    /*server.overworld().gameRules.set(net.minecraft.world.level.gamerules.GameRules.PVP, allowed, server)
    *///?} else
    server.setPvpAllowed(allowed)
}

fun setWhitelistEnabled(server: MinecraftServer, enabled: Boolean) {
    //? if >=1.21.9 {
    /*server.setUsingWhitelist(enabled)
    *///?} else
    server.playerList.setUsingWhiteList(enabled)
}

/** The server a player is on (the field became private in newer versions). */
val ServerPlayer.hostServer: MinecraftServer
    //? if >=1.21.11 {
    /*get() = level().server
    *///?} else
    get() = (level() as ServerLevel).server

/** The server's player list, or null while it is not set up (nullable only in some versions' mappings). */
val MinecraftServer.playerListOrNull: net.minecraft.server.players.PlayerList?
    get() = playerList

/** The profile's name, or null (nullable in older authlib, a non-null record field in 26.4). */
val GameProfile.nameOrNull: String?
    get() = name

/** Permission level 2 (game master), as used by /gamemode and friends. */
fun CommandSourceStack.isGameMaster(): Boolean =
    //? if >=1.21.11 {
    /*permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)
    *///?} else
    hasPermission(2)

// ---------------------------------------------------------------- lists

/** Scroll offset of a list (a field before 1.21.4, accessor methods after). */
var net.minecraft.client.gui.components.events.GuiEventListener.scrollY: Double
    //? if >=1.21.4 {
    /*get() = (this as net.minecraft.client.gui.components.AbstractScrollArea).scrollAmount()
    set(value) { (this as net.minecraft.client.gui.components.AbstractScrollArea).setScrollAmount(value) }
    *///?} else {
    get() = (this as net.minecraft.client.gui.components.AbstractSelectionList<*>).scrollAmount
    set(value) { (this as net.minecraft.client.gui.components.AbstractSelectionList<*>).setScrollAmount(value) }
    //?}

// ---------------------------------------------------------------- profiles

/** A copy of [profile] under another UUID, keeping its properties (profiles are immutable records since 1.21.9). */
fun withId(profile: GameProfile, id: java.util.UUID): GameProfile {
    //? if >=1.21.9 {
    /*return GameProfile(id, profile.name(), profile.properties())
    *///?} else {
    val out = GameProfile(id, profile.name)
    out.properties.putAll(profile.properties)
    return out
    //?}
}

/** A profile carrying one property (for tests and offline skins). */
fun profileWith(id: java.util.UUID, name: String, property: com.mojang.authlib.properties.Property): GameProfile {
    //? if >=1.21.9 {
    /*return GameProfile(id, name, com.mojang.authlib.properties.PropertyMap(com.google.common.collect.ImmutableMultimap.of(property.name(), property)))
    *///?} else {
    val out = GameProfile(id, name)
    out.properties.put(property.name, property)
    return out
    //?}
}

// ---------------------------------------------------------------- commands and addresses

/** Suggests the [names] that start with what was typed (what SharedSuggestionProvider.suggest did). */
fun suggestMatching(
    names: Iterable<String>,
    builder: com.mojang.brigadier.suggestion.SuggestionsBuilder,
): java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> {
    val typed = builder.remainingLowerCase
    for (name in names) if (name.lowercase().startsWith(typed)) builder.suggest(name)
    return builder.buildFuture()
}

fun serverAddress(host: String, port: Int): net.minecraft.client.multiplayer.resolver.ServerAddress =
    //? if >=26.4 {
    /*net.minecraft.client.multiplayer.resolver.ServerAddress(host, port, net.minecraft.network.QueryProperties.EMPTY)
    *///?} else
    net.minecraft.client.multiplayer.resolver.ServerAddress(host, port)

/** Shows or hides a widget (the `visible` field became protected in 26.4). */
fun net.minecraft.client.gui.components.AbstractWidget.setShown(shown: Boolean) {
    //? if >=26.4 {
    /*setVisible(shown)
    *///?} else
    visible = shown
}

//? if >=26.4 {
/*/** The mouse position in GUI coordinates (26.4 render methods no longer receive it). */
fun guiMouseX(): Int {
    val mc = Minecraft.getInstance()
    return mc.mouseHandler.getScaledXPos(mc.window).toInt()
}

fun guiMouseY(): Int {
    val mc = Minecraft.getInstance()
    return mc.mouseHandler.getScaledYPos(mc.window).toInt()
}
*///?}

/** Suggests the names of the players online (26.4 only accepts Minecraft's own suggestion wrappers). */
fun onlinePlayerSuggestions(): com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> =
    //? if >=26.4 {
    /*net.minecraft.commands.suggestions.SuggestionProviders.serverOnly { server, _, builder ->
        suggestMatching(server.playerList.players.map { it.gameProfile.name }, builder)
    }
    *///?} else {
    com.mojang.brigadier.suggestion.SuggestionProvider { ctx, builder ->
        suggestMatching(ctx.source.server.playerList.players.map { it.gameProfile.name }, builder)
    }
    //?}

/** A namespaced id ("permalan:skin"); the factory method only exists from 1.21. */
fun resourceId(namespace: String, path: String): ResourceLocation =
    //? if >=1.21 {
    ResourceLocation.fromNamespaceAndPath(namespace, path)
    //?} else
    /*ResourceLocation(namespace, path)*/

/**
 * Sends one of PermaLAN's own S2C play packets. From 1.20.5 the payload is a CustomPacketPayload;
 * before, the packet carries the id and the bytes [write] produces.
 */
fun sendCustomPayload(player: net.minecraft.server.level.ServerPlayer, id: ResourceLocation, payload: Any, write: (net.minecraft.network.FriendlyByteBuf) -> Unit) {
    //? if forge {
    /*// Forge 1.20.1 does not route raw custom payload packets to mods: PermaLanForge installs
    // a SimpleChannel-based sender at startup (Kotlin cannot reference the Java loader layer here).
    val sender = dev.permalan.PermaLan.payloadSender ?: error("PermaLanForge did not install the payload sender")
    sender(player, id, payload)
    *///?} else if >=1.20.5 {
    player.connection.send(
        net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(payload as net.minecraft.network.protocol.common.custom.CustomPacketPayload),
    )
    //?} else {
    /*val buf = net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer())
    write(buf)
    player.connection.send(net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket(id, buf))
    *///?}
}

// ---------------------------------------------------------------- 1.20.1
// Thresholds below are ">=1.20.5": only 1.20.1 and 1.21+ are built, so the exact version where
// each API changed between them does not matter yet.

//? if >=1.20.5 {
typealias ToastId = net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId
//?} else
/*typealias ToastId = net.minecraft.client.gui.components.toasts.SystemToast.SystemToastIds*/

val TOAST_PERIODIC: ToastId =
    //? if >=1.20.5 {
    net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION
    //?} else
    /*net.minecraft.client.gui.components.toasts.SystemToast.SystemToastIds.PERIODIC_NOTIFICATION*/

val TOAST_UNSECURE: ToastId =
    //? if >=1.20.5 {
    net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.UNSECURE_SERVER_WARNING
    //?} else
    /*net.minecraft.client.gui.components.toasts.SystemToast.SystemToastIds.UNSECURE_SERVER_WARNING*/

//? if >=1.20.5 {
typealias MessageScreen = net.minecraft.client.gui.screens.GenericMessageScreen
//?} else
/*typealias MessageScreen = net.minecraft.client.gui.screens.GenericDirtMessageScreen*/

/** Reads a gzipped NBT file such as level.dat. */
fun readNbtFile(path: Path): CompoundTag =
    //? if >=1.20.5 {
    net.minecraft.nbt.NbtIo.readCompressed(path, net.minecraft.nbt.NbtAccounter.unlimitedHeap())
    //?} else
    /*net.minecraft.nbt.NbtIo.readCompressed(path.toFile())*/

fun writeNbtFile(tag: CompoundTag, path: Path) {
    //? if >=1.20.5 {
    net.minecraft.nbt.NbtIo.writeCompressed(tag, path)
    //?} else
    /*net.minecraft.nbt.NbtIo.writeCompressed(tag, path.toFile())*/
}

/** A server-list entry that is not LAN or Realms. */
fun otherServerData(name: String, ip: String): net.minecraft.client.multiplayer.ServerData =
    //? if >=1.20.5 {
    net.minecraft.client.multiplayer.ServerData(name, ip, net.minecraft.client.multiplayer.ServerData.Type.OTHER)
    //?} else
    /*net.minecraft.client.multiplayer.ServerData(name, ip, false)*/

fun connectToServer(
    screen: Screen,
    mc: Minecraft,
    address: net.minecraft.client.multiplayer.resolver.ServerAddress,
    data: net.minecraft.client.multiplayer.ServerData,
) {
    //? if >=1.20.5 {
    net.minecraft.client.gui.screens.ConnectScreen.startConnecting(screen, mc, address, data, false, null)
    //?} else
    /*net.minecraft.client.gui.screens.ConnectScreen.startConnecting(screen, mc, address, data, false)*/
}

/** Opens a singleplayer world; [onCancel] runs if the player backs out (1.21+ only). */
fun Minecraft.openLocalWorld(levelId: String, lastScreen: Screen?, onCancel: () -> Unit) {
    //? if >=1.20.5 {
    createWorldOpenFlows().openWorld(levelId) { onCancel() }
    //?} else
    /*createWorldOpenFlows().loadLevel(lastScreen ?: net.minecraft.client.gui.screens.TitleScreen(), levelId)*/
}

/** A server-list icon the game accepts, or null (the check only exists from 1.20.5). */
fun validServerIcon(bytes: ByteArray): ByteArray? =
    //? if >=1.20.5 {
    net.minecraft.client.multiplayer.ServerData.validateIcon(bytes)
    //?} else
    /*bytes*/

/** Marks a server-list entry as answered (no such state before 1.20.5). */
fun markPinged(data: net.minecraft.client.multiplayer.ServerData) {
    //? if >=1.20.5 {
    data.setState(net.minecraft.client.multiplayer.ServerData.State.SUCCESSFUL)
    //?} else
    /*data.pinged = true*/
}

fun EditBox.cursorToEnd() {
    //? if >=1.20.5 {
    moveCursorToEnd(false)
    //?} else
    /*moveCursorToEnd()*/
}

fun multiLineLabel(font: Font, width: Int, maxLines: Int, text: Component): MultiLineLabel =
    //? if >=1.20.5 {
    MultiLineLabel.create(font, width, maxLines, text)
    //?} else
    /*MultiLineLabel.create(font, text, width, maxLines)*/

/** The player's latency in ms. */
fun ServerPlayer.latencyMs(): Int =
    //? if >=1.20.5 {
    connection.latency()
    //?} else
    /*latency*/
