package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lets "Direct Connection" accept a pasted PermaLAN invite (vanilla treats it as an invalid address). */
@Mixin(DirectJoinServerScreen.class)
public abstract class DirectJoinServerScreenMixin extends net.minecraft.client.gui.screens.Screen {
    protected DirectJoinServerScreenMixin(net.minecraft.network.chat.Component title) { super(title); }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void permalan$setupInviteField(CallbackInfo ci) {
        if (ipEdit != null) this.addRenderableWidget(ServerListBridge.setupInviteField(ipEdit, net.minecraft.client.Minecraft.getInstance().options.lastMpIp));
    }

    @Shadow private Button selectButton;
    @Shadow private EditBox ipEdit;

    @Inject(method = "updateSelectButtonStatus()V", at = @At("TAIL"))
    private void permalan$acceptInvite(CallbackInfo ci) {
        if (ipEdit != null) ServerListBridge.stripBeforeInvite(ipEdit);
        if (selectButton != null && ipEdit != null && ServerListBridge.isPermaLan(ipEdit.getValue())) {
            selectButton.active = true;
        }
    }
}
