package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.permalan.client.ServerListBridge;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Permanent worlds are joined from the server list, never opened from Singleplayer. Vanilla's list is
 * filtered in {@link WorldSelectionListMixin}; menu mods that build their own world list (Dreams Menu,
 * etc.) read the summaries straight from here, so filter them at the source too.
 */
@Mixin(LevelStorageSource.class)
public abstract class LevelStorageSourceMixin {
    @ModifyReturnValue(method = "loadLevelSummaries", at = @At("RETURN"))
    private CompletableFuture<List<LevelSummary>> permalan$dropPermanent(CompletableFuture<List<LevelSummary>> original) {
        return original.thenApply(levels -> {
            List<LevelSummary> kept = new ArrayList<>(levels.size());
            for (LevelSummary summary : levels) {
                if (!ServerListBridge.isPermanentWorld(summary.getLevelId())) kept.add(summary);
            }
            return kept;
        });
    }
}
