package com.lunares.blockfield.client.tacz;

import com.tacz.guns.resource.modifier.custom.HeadShotModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Attachments no longer modify headshot damage; suppress misleading attachment tooltip lines. */
@Mixin(HeadShotModifier.HeadShotJsonProperty.class)
public abstract class HeadShotModifierMixin {
    @Inject(method = "initComponents", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$hideNativeHeadshotComponent(CallbackInfo ci) {
        ci.cancel();
    }
}
