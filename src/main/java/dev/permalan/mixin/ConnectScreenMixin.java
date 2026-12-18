package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
//? if >=1.20.5
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Safety net for menu mods that replace the Multiplayer screen (Dreams Menu, etc.) and connect to a
 * server entry directly: a PermaLAN entry's "address" is an invite, never a host, so route it through
 * the PermaLAN join flow instead of resolving it (which would fail and log the invite).
 */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenMixin {
    @Inject(method = "startConnecting", at = @At("HEAD"), cancellable = true)
    private static void permalan$routeInvite(Screen parent, Minecraft mc, ServerAddress address, ServerData data,
                                             //? if >=1.20.5 {
                                             boolean quickPlay, TransferState transfer, CallbackInfo ci) {
                                             //?} else
                                             /*boolean quickPlay, CallbackInfo ci) {*/
        if (data != null && ServerListBridge.isPermaLan(data.ip)) {
            ServerListBridge.join(parent, data);
            ci.cancel();
        }
    }
}
