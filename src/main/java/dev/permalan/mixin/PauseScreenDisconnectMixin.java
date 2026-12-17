package dev.permalan.mixin;

import dev.permalan.client.ActiveJoin;
import net.minecraft.client.gui.screens.PauseScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=1.21.9 {
/*@Mixin(net.minecraft.client.Minecraft.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "disconnectFromWorld", at = @At("HEAD"))
*///?} else {
@Mixin(PauseScreen.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "onDisconnect()V", at = @At("HEAD"))
//?}
    private void permalan$onDisconnect(CallbackInfo ci) {
        ActiveJoin.clear();
    }
}
