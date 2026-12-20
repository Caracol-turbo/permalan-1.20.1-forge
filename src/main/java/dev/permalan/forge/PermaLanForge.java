package dev.permalan.forge;

import dev.permalan.PermaLan;

import dev.permalan.client.PermaLanClient;
import net.minecraft.commands.Commands;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import dev.permalan.skins.SkinCommand;

@Mod(PermaLan.MOD_ID)
public class PermaLanForge {

    public PermaLanForge() {
        // PermaLAN is a client-side mod (the world is hosted by an integrated server): on a
        // dedicated server it stays inert.
        if (FMLEnvironment.dist != Dist.CLIENT) return;

        PermaLan.setModList(() -> ModList.get().getMods().stream()
            .map(mod -> mod.getModId() + "@" + mod.getVersion())
            .toList());
        PermaLan.versionProvider = () -> ModList.get().getModContainerById(PermaLan.MOD_ID)
            .map(c -> c.getModInfo().getVersion().toString()).orElse(null);
        PermaLan.INSTANCE.init("forge");
        // Compat.sendCustomPayload routes through here on Forge: raw custom payload packets are
        // not routed to mods, so PermaLAN's payloads travel over a SimpleChannel instead.
        PermaLan.payloadSender = (player, id, payload) -> {
            PermaLanForgeNet.sendToPlayer(player, id, payload);
            return kotlin.Unit.INSTANCE;
        };
        PermaLanForgeAuth.register();
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> {
            SkinCommand.INSTANCE.register(event.getDispatcher());
            dev.permalan.commands.PingCommand.INSTANCE.register(event.getDispatcher());
        });
    }

    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
            Commands.literal("permalan")
                // Only whoever runs the world (the current host) may use /permalan; guests don't see it.
                .requires(src -> PermaLanClient.isLocalHost())
                .then(Commands.literal("enable").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> PermaLanClient.enable(), false);
                    return 1;
                }))
                .then(Commands.literal("status").executes(ctx -> {
                    PermaLanClient.openStatus();
                    return 1;
                }))
                .then(Commands.literal("address").executes(ctx -> {
                    PermaLanClient.address();
                    return 1;
                }))
                .then(Commands.literal("invite").executes(ctx -> {
                    PermaLanClient.invite();
                    return 1;
                }))
                .then(Commands.literal("sync").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> PermaLanClient.syncNow(), false);
                    return 1;
                }))
        );
    }
}