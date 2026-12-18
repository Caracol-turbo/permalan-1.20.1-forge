package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import dev.permalan.invite.Invite;
import dev.permalan.invite.InviteCodec;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.EditServerScreen;
import net.minecraft.client.resources.language.I18n;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla rejects a PermaLAN invite as "invalid address": accept it so it can be saved in the server list. */
@Mixin(EditServerScreen.class)
public abstract class EditServerScreenMixin extends net.minecraft.client.gui.screens.Screen {
    protected EditServerScreenMixin(net.minecraft.network.chat.Component title) { super(title); }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void permalan$setupInviteField(CallbackInfo ci) {
        if (ipEdit != null) this.addRenderableWidget(ServerListBridge.setupInviteField(ipEdit, serverData.ip));
    }

    @Shadow private Button addButton;
    @Shadow private EditBox ipEdit;
    @Shadow @org.spongepowered.asm.mixin.Final private net.minecraft.client.multiplayer.ServerData serverData;
    @Shadow private EditBox nameEdit;

    @Inject(method = "updateAddButtonStatus()V", at = @At("TAIL"))
    private void permalan$acceptInvite(CallbackInfo ci) {
        if (ipEdit != null) ServerListBridge.stripBeforeInvite(ipEdit);
        if (addButton != null && ipEdit != null && ServerListBridge.isPermaLan(ipEdit.getValue())) {
            // A blank name is fine: onAdd fills it from the invite (newer versions start the name empty)
            addButton.active = true;
        }
    }

    @Inject(method = "onAdd()V", at = @At("HEAD"))
    private void permalan$fillNameFromInvite(CallbackInfo ci) {
        if (ipEdit == null || nameEdit == null) return;
        if (!ServerListBridge.isPermaLan(ipEdit.getValue())) return;
        String current = nameEdit.getValue();
        if (!current.isBlank() && !current.equals(I18n.get("selectServer.defaultName"))) return;
        Invite invite = InviteCodec.INSTANCE.decode(ipEdit.getValue());
        String name = invite != null && !invite.getName().isBlank() ? invite.getName() : "PermaLAN";
        nameEdit.setValue(name);
    }
}
