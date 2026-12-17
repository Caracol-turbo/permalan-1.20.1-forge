package dev.permalan.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.PrimaryLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets PermaLAN drop the host player stored in level.dat of a permanent world. */
@Mixin(PrimaryLevelData.class)
public interface PrimaryLevelDataAccessor {
    @Mutable
    @Accessor("loadedPlayerTag")
    void permalan$setLoadedPlayerTag(CompoundTag tag);
}
