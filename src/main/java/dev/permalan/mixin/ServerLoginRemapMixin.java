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
}
