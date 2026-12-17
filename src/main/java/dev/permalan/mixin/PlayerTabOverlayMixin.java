package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.permalan.client.ActiveJoin;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla only draws player heads in the Tab list on encrypted (online-mode) connections. A
 * permanent world runs offline-mode for guests, and PermaLAN already syncs everyone's skin: show
 * the heads there too. ModifyExpressionValue chains with other mods touching the same check.
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    @ModifyExpressionValue(
        method = "render",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;isEncrypted()Z")
    )
    private boolean permalan$showHeads(boolean encrypted) {
        return encrypted || ActiveJoin.current() != null;
    }
}
