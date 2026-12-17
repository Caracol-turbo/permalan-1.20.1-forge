package dev.permalan.mixin;

import dev.permalan.client.Backups;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Singleplayer: a "PermaLAN backups" button (top right) when there are backups to manage. */
@Mixin(SelectWorldScreen.class)
public abstract class SelectWorldScreenMixin extends Screen {
    protected SelectWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void permalan$backupsButton(CallbackInfo ci) {
        if (!Backups.any()) return;
        addRenderableWidget(Button.builder(Component.translatable("permalan.backups.open"), b -> Backups.open(this))
            .bounds(this.width - 128, 6, 122, 20).build());
    }
}
