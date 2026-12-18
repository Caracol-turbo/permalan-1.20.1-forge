package dev.permalan.mixin;

import dev.permalan.commands.LivePing;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.20.2 {
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
//?} else {
/*import net.minecraft.network.protocol.game.ServerboundPongPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
*///?}

/** Hands the pongs for /ping's own pings to LivePing. */
//? if >=1.20.2 {
@Mixin(ServerCommonPacketListenerImpl.class)
//?} else
/*@Mixin(ServerGamePacketListenerImpl.class)*/
public abstract class PongMixin {
    @Inject(method = "handlePong", at = @At("HEAD"), cancellable = true)
    private void permalan$livePing(ServerboundPongPacket packet, CallbackInfo ci) {
        if (LivePing.onPong(packet.getId())) ci.cancel();
    }
}
