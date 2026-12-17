package dev.permalan.mixin;

import dev.permalan.client.JoinPermaLanScreen;
import dev.permalan.client.ServerListBridge;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(JoinMultiplayerScreen.class)
public abstract class JoinMultiplayerScreenMixin {

    @Shadow
    protected net.minecraft.client.gui.screens.multiplayer.ServerSelectionList serverSelectionList;

    @Shadow
    private net.minecraft.client.multiplayer.ServerList servers;

    @Inject(method = "init()V", at = @At("TAIL"))
    private void permalan$onInit(CallbackInfo ci) {
        // Show entries added from the PermaLAN screen while this screen was in the background.
        if (serverSelectionList != null && servers != null) {
            // Permanent worlds are listed here instead of in Singleplayer.
            ServerListBridge.ensurePermanentEntries(servers);
            serverSelectionList.updateOnlineServers(servers);
        }
        JoinPermaLanScreen.closeActiveP2pIfDisconnected();
    }

    @Inject(method = "join(Lnet/minecraft/client/multiplayer/ServerData;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$join(ServerData data, CallbackInfo ci) {
        if (ServerListBridge.isPermaLan(data.ip)) {
            ServerListBridge.join((JoinMultiplayerScreen) (Object) this, data);
            ci.cancel();
        }
    }
}
