package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftServer.class)
public abstract class ServerSaveMixin {

    @Inject(method = "saveEverything(ZZZ)Z", at = @At("RETURN"))
    private void permalan$onSaveEverything(
        boolean suppressLog,
        boolean flush,
        boolean force,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            PermaLanClient.onServerSaved((MinecraftServer) (Object) this, suppressLog, flush, force);
        }
    }
}
