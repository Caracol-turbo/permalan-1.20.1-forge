package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import dev.permalan.skins.SkinService;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.storage.WorldData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Shadow @Final private MinecraftServer server;

    // @ModifyExpressionValue (not @Redirect): chains with other mods touching PlayerList.load, and avoids
    // MixinExtras' redirect wrapper, which crashed on Fabric Loader 0.19.3 in large packs (Limodded).
    //? if >=1.21.9 {
    /*@ModifyExpressionValue(method = "loadPlayerData", at = @At(value = "INVOKE",
    *///?} else
    @ModifyExpressionValue(method = "load", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/WorldData;getLoadedPlayerTag()Lnet/minecraft/nbt/CompoundTag;"))
    private CompoundTag permalan$ignoreLevelDatPlayer(CompoundTag original) {
        if (server instanceof IntegratedServer s && PermaLanClient.isPermanentWorld(s)) return null;
        return original;
    }

    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void permalan$onPlayerJoin(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        SkinService.onJoinStatic(player);
        dev.permalan.client.GuestLink.onPlayerJoined(player);
    }
}
