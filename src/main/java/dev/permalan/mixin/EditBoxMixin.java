package dev.permalan.mixin;

//? if fabric || neoforge {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//?}
import dev.permalan.client.ServerListBridge;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiFunction;

/**
 * Any text box holding a PermaLAN invite (a secret) shows it masked and can hold it whole. The vanilla
 * server screens get this from {@link ServerListBridge#setupInviteField}; this covers boxes from menu
 * mods that replace those screens (Dreams Menu, etc.).
 */
@Mixin(EditBox.class)
public abstract class EditBoxMixin {
    @Shadow private String value;
    @Shadow private int maxLength;

    //? if >=1.21.11 {
    /*// Formatting goes through applyFormat(String, int) since the formatter list replaced the BiFunction.
    @Inject(method = "applyFormat", at = @At("HEAD"), cancellable = true)
    private void permalan$maskInvite(String text, int firstIndex,
                                     org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<FormattedCharSequence> cir) {
        if (ServerListBridge.isPermaLan(value)) {
            String masked = ServerListBridge.maskedInvite(text, firstIndex, value);
            if (!masked.equals(text)) cir.setReturnValue(FormattedCharSequence.forward(masked, Style.EMPTY));
        }
    }
    *///?} else if fabric || neoforge {
    @WrapOperation(method = "renderWidget", at = @At(value = "INVOKE",
        target = "Ljava/util/function/BiFunction;apply(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object permalan$maskInvite(BiFunction<Object, Object, Object> formatter, Object text, Object firstIndex,
                                       Operation<Object> original) {
        if (text instanceof String s && firstIndex instanceof Integer i && ServerListBridge.isPermaLan(value)) {
            String masked = ServerListBridge.maskedInvite(s, i, value);
            if (!masked.equals(s)) return FormattedCharSequence.forward(masked, Style.EMPTY);
        }
        return original.call(formatter, text, firstIndex);
    }
    //?} else {
    /*// Forge 1.20.1 does not bundle MixinExtras: the same masking with Mixin core's @Redirect.
    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
        target = "Ljava/util/function/BiFunction;apply(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object permalan$maskInvite(BiFunction<Object, Object, Object> formatter, Object text, Object firstIndex) {
        if (text instanceof String s && firstIndex instanceof Integer i && ServerListBridge.isPermaLan(value)) {
            String masked = ServerListBridge.maskedInvite(s, i, value);
            if (!masked.equals(s)) return FormattedCharSequence.forward(masked, Style.EMPTY);
        }
        return formatter.apply(text, firstIndex);
    }
    *///?}

    @Inject(method = "insertText", at = @At("HEAD"))
    private void permalan$roomForInvite(String text, CallbackInfo ci) {
        if (maxLength < 4096 && (ServerListBridge.isPermaLan(text) || ServerListBridge.isPermaLan(value))) maxLength = 4096;
    }

    @Inject(method = "setValue", at = @At("HEAD"))
    private void permalan$roomForInviteValue(String text, CallbackInfo ci) {
        if (maxLength < 4096 && ServerListBridge.isPermaLan(text)) maxLength = 4096;
    }
}
