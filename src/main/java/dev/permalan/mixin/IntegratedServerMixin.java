package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {

    @Inject(method = "<init>", at = @At("TAIL"))
    private void permalan$onCreated(CallbackInfo ci) {
        PermaLanClient.onIntegratedServerCreated((IntegratedServer) (Object) this);
    }

    //? if >=26.3 {
    /*@Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("RETURN"))
    private void permalan$onPublishServer(net.minecraft.server.MinecraftServer.MultiplayerScope scope, int port, CallbackInfoReturnable<Boolean> cir) {
    *///?} else if >=26.2 {
    /*@Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;Lnet/minecraft/world/level/GameType;ZI)Z", at = @At("RETURN"))
    private void permalan$onPublishServer(net.minecraft.server.MinecraftServer.MultiplayerScope scope, GameType gameMode, boolean cheats, int port, CallbackInfoReturnable<Boolean> cir) {
    *///?} else {
    @Inject(method = "publishServer", at = @At("RETURN"))
    private void permalan$onPublishServer(GameType gameMode, boolean cheats, int port, CallbackInfoReturnable<Boolean> cir) {
    //?}
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            PermaLanClient.onLanOpened((IntegratedServer) (Object) this, port);
        }
    }

    /**
     * Vanilla LAN forces the published game mode on everyone who joins. In a permanent world the
     * host rotates, so players keep their own saved mode, as on a dedicated server; new players get
     * the world's default mode.
     */
    @Inject(method = "getForcedGameType", at = @At("HEAD"), cancellable = true)
    private void permalan$keepOwnGameMode(CallbackInfoReturnable<GameType> cir) {
        if (PermaLanClient.isPermanentWorld((IntegratedServer) (Object) this)) {
            cir.setReturnValue(null);
        }
    }
}
