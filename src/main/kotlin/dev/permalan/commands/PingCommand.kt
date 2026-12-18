package dev.permalan.commands

import dev.permalan.compat.isOwner
import dev.permalan.compat.hostServer
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer

/** /ping, /ping <player>, /ping all: round-trip latency to the host, measured when asked (see [LivePing]). */
object PingCommand {
    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            Commands.literal("ping")
                .executes { ctx -> self(ctx) }
                .then(Commands.literal("all").executes { ctx -> all(ctx) })
                .then(
                    Commands.argument("player", StringArgumentType.word())
                        .suggests(dev.permalan.compat.onlinePlayerSuggestions())
                        .executes { ctx -> other(ctx, StringArgumentType.getString(ctx, "player")) }
                )
        )
    }

    private fun self(ctx: CommandContext<CommandSourceStack>): Int {
        val player = ctx.source.player ?: return 0
        report(ctx.source, "permalan.ping.self", player)
        return 1
    }

    private fun other(ctx: CommandContext<CommandSourceStack>, name: String): Int {
        val player = ctx.source.server.playerList.getPlayerByName(name)
        if (player == null) {
            ctx.source.sendFailure(Component.translatable("permalan.ping.not_found", name))
            return 0
        }
        report(ctx.source, "permalan.ping.other", player)
        return 1
    }

    private fun all(ctx: CommandContext<CommandSourceStack>): Int {
        val players = ctx.source.server.playerList.players.sortedBy { it.gameProfile.name.lowercase() }
        ctx.source.sendSuccess({ Component.translatable("permalan.ping.all_header", players.size) }, false)
        for (p in players) report(ctx.source, "permalan.ping.other", p)
        return players.size
    }

    private fun isHost(player: ServerPlayer): Boolean = isOwner(player.hostServer, player)

    /** Sends the player's line once their pong is back (or a "no reply" line after 5 s). */
    private fun report(source: CommandSourceStack, key: String, player: ServerPlayer) {
        if (isHost(player)) {
            source.sendSuccess({ Component.translatable("permalan.ping.host", player.gameProfile.name) }, false)
            return
        }
        LivePing.measure(player) { ms ->
            val value = if (ms != null) {
                msText(ms)
            } else {
                Component.translatable("permalan.ping.no_reply").withStyle(ChatFormatting.RED)
            }
            source.sendSuccess({ Component.translatable(key, player.gameProfile.name, value) }, false)
        }
    }

    private fun msText(ms: Int): Component {
        val color = when {
            ms < 80 -> ChatFormatting.GREEN
            ms < 180 -> ChatFormatting.YELLOW
            else -> ChatFormatting.RED
        }
        return Component.literal("$ms ms").withStyle(color)
    }
}
