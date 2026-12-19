package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {

    //? if >=1.20.5 {
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;Z)V", at = @At("HEAD"))
    private void permalan$onClientDisconnect(Screen nextScreen, boolean keepResourcePacks, CallbackInfo ci) {
        PermaLanClient.onClientDisconnect();
    }
    //?} else {
    /*// Before 1.20.5 leaving a world goes through clearLevel.
    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"))
    private void permalan$onClientDisconnect(Screen nextScreen, CallbackInfo ci) {
        PermaLanClient.onClientDisconnect();
    }
    *///?}
}
