package dev.permalan.skins

import dev.permalan.compat.isGameMaster
import dev.permalan.compat.isOwner
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import java.util.concurrent.CompletableFuture

object SkinCommand {

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            Commands.literal("skin")
                .then(
                    Commands.literal("url").then(
                        Commands.argument("url", StringArgumentType.string())
                            .executes { ctx -> url(ctx, "classic") }
                            .then(Commands.literal("slim").executes { ctx -> url(ctx, "slim") })
                            .then(Commands.literal("classic").executes { ctx -> url(ctx, "classic") })
                    )
                )
                .then(Commands.literal("reset").executes { ctx -> reset(ctx) })
                .then(
                    Commands.literal("set").then(
                        Commands.argument("player", StringArgumentType.word())
                            // Online players (the skin index is keyed by player, so these are the useful ones).
                            .suggests(dev.permalan.compat.onlinePlayerSuggestions())
                            .then(
                            Commands.argument("name", StringArgumentType.word())
                                .executes { ctx -> setOther(ctx) }
                        )
                    )
                )
                .then(
                    Commands.argument("name", StringArgumentType.word())
                        .executes { ctx -> setName(ctx) }
                )
        )
    }

    private fun check(source: CommandSourceStack, requiresAdmin: Boolean): Component? {
        if (!SkinService.settings.skinsEnabled) {
            return Component.translatable("permalan.skin.error.disabled")
        }
        // The current host runs the world, so it is an admin here even with commands off
        // (a permanent world usually has them off, and then nobody would be a game master).
        val admin = source.isGameMaster() || source.player?.let { isOwner(source.server, it) } == true
        if (requiresAdmin && !admin) {
            return Component.translatable("permalan.skin.error.admin_only")
        }
        if (!requiresAdmin && !admin && !SkinService.settings.customSkinCommands) {
            return Component.translatable("permalan.skin.error.not_allowed")
        }
        return null
    }

    private fun setName(ctx: CommandContext<CommandSourceStack>): Int {
        val source = ctx.source
        check(source, false)?.let { source.sendFailure(it); return 0 }
        val player = source.player
        if (player == null) {
            source.sendFailure(Component.translatable("permalan.skin.error.player_only"))
            return 0
        }
        reply(source, SkinService.setFromName(source.server, player, StringArgumentType.getString(ctx, "name")))
        return 1
    }

    private fun url(ctx: CommandContext<CommandSourceStack>, model: String): Int {
        val source = ctx.source
        check(source, false)?.let { source.sendFailure(it); return 0 }
        val player = source.player
        if (player == null) {
            source.sendFailure(Component.translatable("permalan.skin.error.player_only"))
            return 0
        }
        reply(
            source,
            SkinService.setFromUrl(source.server, player, StringArgumentType.getString(ctx, "url"), model),
        )
        return 1
    }

    private fun reset(ctx: CommandContext<CommandSourceStack>): Int {
        val source = ctx.source
        check(source, false)?.let { source.sendFailure(it); return 0 }
        val player = source.player
        if (player == null) {
            source.sendFailure(Component.translatable("permalan.skin.error.player_only"))
            return 0
        }
        reply(source, SkinService.reset(source.server, player))
        return 1
    }

    private fun setOther(ctx: CommandContext<CommandSourceStack>): Int {
        val source = ctx.source
        val server = source.server
        val targetName = StringArgumentType.getString(ctx, "player")
        val target = server.playerList.getPlayerByName(targetName)
        // Changing your own skin follows the same rule as /skin <name>; other players need an admin.
        check(source, requiresAdmin = target == null || target != source.player)?.let { source.sendFailure(it); return 0 }
        if (target == null) {
            source.sendFailure(Component.translatable("permalan.skin.error.player_not_found"))
            return 0
        }
        reply(
            source,
            SkinService.setFromName(server, target, StringArgumentType.getString(ctx, "name")),
        )
        return 1
    }

    private fun reply(source: CommandSourceStack, future: CompletableFuture<Pair<Boolean, Component>>) {
        val server = source.server
        future.whenComplete { result, _ ->
            val ok = result?.first ?: false
            val message = result?.second ?: Component.translatable("permalan.skin.error.network")
            server.execute {
                if (ok) {
                    source.sendSuccess({ message }, false)
                } else {
                    source.sendFailure(message)
                }
            }
        }
    }
}
