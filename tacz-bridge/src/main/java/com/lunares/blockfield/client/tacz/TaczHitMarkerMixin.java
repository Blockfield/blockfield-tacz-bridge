package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.mojang.blaze3d.platform.Window;
import com.tacz.guns.client.event.RenderCrosshairEvent;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runtime-only suppression of TaCZ hit/headshot/kill crosshair markers while a built-in V3 hit
 * feedback style is enabled in mod settings. Never mutates TaCZ or TaCZ Tweaks config files.
 */
@Mixin(RenderCrosshairEvent.class)
public abstract class TaczHitMarkerMixin {
    @Inject(method = "renderHitMarker", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$suppressHitMarker(
            GuiGraphics graphics, Window window, CallbackInfo ci) {
        if (BlockfieldClientBridges.host().shouldSuppressNativeHitMarkers()) ci.cancel();
    }
}
