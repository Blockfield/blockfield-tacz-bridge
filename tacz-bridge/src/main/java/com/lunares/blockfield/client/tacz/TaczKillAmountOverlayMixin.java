package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.client.gui.overlay.KillAmountOverlay;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runtime-only suppression of TaCZ {@link KillAmountOverlay} while a built-in V3 hit feedback style
 * is enabled in mod settings. Never writes {@code KILL_AMOUNT_ENABLE} to {@code tacz-client.toml}.
 */
@Mixin(KillAmountOverlay.class)
public abstract class TaczKillAmountOverlayMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$suppressKillAmount(
            GuiGraphics graphics, DeltaTracker delta, CallbackInfo ci) {
        if (BlockfieldClientBridges.host().shouldSuppressNativeHitMarkers()) ci.cancel();
    }
}
