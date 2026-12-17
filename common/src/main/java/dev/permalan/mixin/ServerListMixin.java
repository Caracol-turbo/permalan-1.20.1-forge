package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An invite entry added with a generic name (menu mods name it after the "address") gets the world's name. */
@Mixin(ServerList.class)
public abstract class ServerListMixin {
    @Inject(method = "add(Lnet/minecraft/client/multiplayer/ServerData;Z)V", at = @At("HEAD"))
    private void permalan$nameInviteEntry(ServerData data, boolean hidden, CallbackInfo ci) {
        ServerListBridge.nameInviteEntry(data);
    }
}
