package dev.permalan.mixin;

import dev.permalan.client.SkinCache;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerInfo.class)
public abstract class PlayerInfoSkinMixin {

    @Inject(method = "getSkin", at = @At("HEAD"), cancellable = true)
    private void permalan$skinOverride(CallbackInfoReturnable<PlayerSkin> cir) {
        PlayerSkin skin = SkinCache.INSTANCE.skinFor(((PlayerInfo) (Object) this).getProfile().getId());
        if (skin != null) {
            cir.setReturnValue(skin);
        }
    }
}
