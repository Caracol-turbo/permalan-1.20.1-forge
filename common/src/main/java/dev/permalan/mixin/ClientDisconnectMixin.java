package dev.permalan.mixin;

import dev.permalan.auth.AuthClient;
import dev.permalan.client.ActiveJoin;
import dev.permalan.client.PermaLanClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {

    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;Z)V", at = @At("HEAD"))
    private void permalan$onClientDisconnect(Screen nextScreen, boolean keepResourcePacks, CallbackInfo ci) {
        PermaLanClient.onClientDisconnect();

        if (nextScreen instanceof DisconnectedScreen) {
            DisconnectionDetails details = ((DisconnectedScreenAccessor) nextScreen).permalan$details();
            if (details.reason().getContents() instanceof TranslatableContents contents
                    && "permalan.auth.failed".equals(contents.getKey())) {
                ActiveJoin.Session session = ActiveJoin.current();
                AuthClient.INSTANCE.onDisconnectReason(
                        "permalan.auth.failed",
                        session == null ? null : session.getCloudId()
                );
            }
        }
    }
}
