package dev.permalan.commands

import dev.permalan.compat.isOwner
import dev.permalan.compat.hostServer
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer

/** /ping, /ping <player>, /ping all: round-trip latency to the host as measured by the server. */
object PingCommand {
    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            Commands.literal("ping")
                .executes { ctx -> self(ctx) }
                .then(Commands.literal("all").executes { ctx -> all(ctx) })
                .then(
                    Commands.argument("player", StringArgumentType.word())
                        .suggests { ctx, builder ->
                            SharedSuggestionProvider.suggest(ctx.source.server.playerList.players.map { it.gameProfile.name }, builder)
                        }
                        .executes { ctx -> other(ctx, StringArgumentType.getString(ctx, "player")) }
                )
        )
    }

    private fun self(ctx: CommandContext<CommandSourceStack>): Int {
        val player = ctx.source.player ?: return 0
        ctx.source.sendSuccess({ line("permalan.ping.self", player) }, false)
        return 1
    }

    private fun other(ctx: CommandContext<CommandSourceStack>, name: String): Int {
        val player = ctx.source.server.playerList.getPlayerByName(name)
        if (player == null) {
            ctx.source.sendFailure(Component.translatable("permalan.ping.not_found", name))
            return 0
        }
        ctx.source.sendSuccess({ line("permalan.ping.other", player) }, false)
        return 1
    }

    private fun all(ctx: CommandContext<CommandSourceStack>): Int {
        val players = ctx.source.server.playerList.players.sortedBy { it.gameProfile.name.lowercase() }
        ctx.source.sendSuccess({ Component.translatable("permalan.ping.all_header", players.size) }, false)
        for (p in players) ctx.source.sendSuccess({ line("permalan.ping.other", p) }, false)
        return players.size
    }

    private fun isHost(player: ServerPlayer): Boolean = isOwner(player.hostServer, player)

    private fun line(key: String, player: ServerPlayer): Component {
        if (isHost(player)) return Component.translatable("permalan.ping.host", player.gameProfile.name)
        val ms = player.connection.latency()
        val color = when {
            ms < 80 -> ChatFormatting.GREEN
            ms < 180 -> ChatFormatting.YELLOW
            else -> ChatFormatting.RED
        }
        return Component.translatable(key, player.gameProfile.name, Component.literal("$ms ms").withStyle(color))
    }
}
