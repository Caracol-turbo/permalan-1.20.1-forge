package dev.permalan.mixin;

import net.minecraft.client.gui.screens.DisconnectedScreen;
//? if >=1.20.5
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DisconnectedScreen.class)
public interface DisconnectedScreenAccessor {

    //? if >=1.20.5 {
    @Accessor("details")
    DisconnectionDetails permalan$details();
    //?} else {
    /*@Accessor("reason")
    net.minecraft.network.chat.Component permalan$reason();
    *///?}
}
