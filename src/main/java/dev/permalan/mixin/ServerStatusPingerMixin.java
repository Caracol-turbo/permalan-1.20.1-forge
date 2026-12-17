package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.UnknownHostException;

@Mixin(ServerStatusPinger.class)
public abstract class ServerStatusPingerMixin {

    @Inject(
        //? if >=1.21.9 {
        /*method = "pingServer(Lnet/minecraft/client/multiplayer/ServerData;Ljava/lang/Runnable;Ljava/lang/Runnable;Lnet/minecraft/server/network/EventLoopGroupHolder;)V",
        *///?} else
        method = "pingServer(Lnet/minecraft/client/multiplayer/ServerData;Ljava/lang/Runnable;Ljava/lang/Runnable;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    //? if >=1.21.9 {
    /*private void permalan$pingServer(ServerData data, Runnable onPing, Runnable onDone, net.minecraft.server.network.EventLoopGroupHolder loops, CallbackInfo ci)
    *///?} else
    private void permalan$pingServer(ServerData data, Runnable onPing, Runnable onDone, CallbackInfo ci)
        throws UnknownHostException {
        if (ServerListBridge.isPermaLan(data.ip)) {
            data.setState(ServerData.State.PINGING);
            ServerListBridge.ping(data, () -> {
                onPing.run();
                onDone.run();
            });
            ci.cancel();
        }
    }
}
