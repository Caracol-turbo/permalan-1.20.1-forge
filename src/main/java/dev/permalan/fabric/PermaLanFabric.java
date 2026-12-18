package dev.permalan.fabric;

import dev.permalan.PermaLan;

import dev.permalan.client.PermaLanClient;
import dev.permalan.client.SkinCache;
import dev.permalan.skins.SkinPayload;
import dev.permalan.skins.SkinCommand;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
//? if >=1.20.5
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModEnvironment;

public class PermaLanFabric implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        PermaLan.setModList(() -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getMetadata().getEnvironment() != ModEnvironment.CLIENT)
            .map(mod -> mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString())
            .toList());
        PermaLan.nestedModIdsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getContainingMod().isPresent())
            .map(mod -> mod.getMetadata().getId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.versionProvider = () -> FabricLoader.getInstance().getModContainer(PermaLan.MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
        PermaLan.INSTANCE.init("fabric");
        PermaLanFabricAuth.register();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            SkinCommand.INSTANCE.register(dispatcher);
            dev.permalan.commands.PingCommand.INSTANCE.register(dispatcher);
        });
        //? if >=1.20.5 {
        PayloadTypeRegistry.playS2C().register(SkinPayload.TYPE, SkinPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(SkinPayload.TYPE, (p, ctx) -> SkinCache.INSTANCE.apply(p));
        PayloadTypeRegistry.playS2C().register(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.TYPE, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p));
        //?} else {
        /*ClientPlayNetworking.registerGlobalReceiver(SkinPayload.ID, (client, handler, buf, sender) -> {
            SkinPayload p = SkinPayload.read(buf);
            client.execute(() -> SkinCache.INSTANCE.apply(p));
        });
        ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.ID, (client, handler, buf, sender) -> {
            dev.permalan.join.WorldInfoPayload p = dev.permalan.join.WorldInfoPayload.read(buf);
            dev.permalan.client.GuestLink.onWorldInfo(p);
        });
        *///?}
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                ClientCommandManager.literal("permalan")
                    // Only whoever runs the world (the current host) may use /permalan; guests don't see it.
                    .requires(src -> PermaLanClient.isLocalHost())
                    .then(ClientCommandManager.literal("enable").executes(ctx -> {
                        ctx.getSource().sendFeedback(PermaLanClient.enable());
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("status").executes(ctx -> {
                        PermaLanClient.openStatus();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("address").executes(ctx -> {
                        PermaLanClient.address();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("invite").executes(ctx -> {
                        PermaLanClient.invite();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("sync").executes(ctx -> {
                        ctx.getSource().sendFeedback(PermaLanClient.syncNow());
                        return 1;
                    }))
            )
        );
    }
}
