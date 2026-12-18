package dev.permalan.mixin;

import com.mojang.authlib.GameProfile;
import dev.permalan.world.PermaLanIdentity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginRemapMixin {

    @Shadow
    @Final
    private MinecraftServer server;

    //? if >=1.20.5 {
    @ModifyVariable(
        // 26.4 splits login into an offline path and an online one (after authentication)
        //? if >=26.4 {
        /*method = {"startOfflineClientVerification", "applyConnectionEncryption"},
        *///?} else
        method = "startClientVerification",
        at = @At("HEAD"),
        argsOnly = true
    )
    private GameProfile permalan$remapProfile(GameProfile profile) {
        if (profile == null || this.server == null) {
            return profile;
        }
        return PermaLanIdentity.remap(this.server, profile);
    }
    //?} else {
    /*@Shadow
    @org.jetbrains.annotations.Nullable
    GameProfile gameProfile;

    // Before 1.20.5 the profile is final (fake profile included) just before the whitelist/ban check.
    @org.spongepowered.asm.mixin.injection.Inject(
        method = "handleAcceptedLogin",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;canPlayerLogin(Ljava/net/SocketAddress;Lcom/mojang/authlib/GameProfile;)Lnet/minecraft/network/chat/Component;")
    )
    private void permalan$remapProfile(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (this.gameProfile != null && this.server != null) {
            this.gameProfile = PermaLanIdentity.remap(this.server, this.gameProfile);
        }
    }
    *///?}
}
