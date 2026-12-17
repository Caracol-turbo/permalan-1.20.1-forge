package dev.permalan.mixin;

import dev.permalan.client.SkinCache;
import net.minecraft.client.multiplayer.PlayerInfo;
//? if >=1.21.9 {
/*import net.minecraft.world.entity.player.PlayerSkin;
*///?} else
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerInfo.class)
public abstract class PlayerInfoSkinMixin {

    @Inject(method = "getSkin", at = @At("HEAD"), cancellable = true)
    private void permalan$skinOverride(CallbackInfoReturnable<PlayerSkin> cir) {
        PlayerSkin skin = SkinCache.INSTANCE.skinFor(((PlayerInfo) (Object) this).getProfile()./*? if >=1.21.9 {*//*id()*//*?} else {*/getId()/*?}*/);
        if (skin != null) {
            cir.setReturnValue(skin);
        }
    }
}
