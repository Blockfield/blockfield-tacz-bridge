package com.lunares.blockfield.client.mixin.parcool;

import com.alrex.parcool.common.action.ActionProcessor;
import com.alrex.parcool.common.action.BehaviorEnforcer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Prevents ParCool's exhaustion sprint lock from sticking permanently after a cross-dimension
 * teleport (match end -> hub): Fabric transfers {@code Parkourability} (and its {@code
 * BehaviorEnforcer}) by reference to the new {@code LocalPlayer}, leaving the original marker
 * polling the discarded, forever-exhausted {@code oldPlayer}.
 */
@Mixin(value = ActionProcessor.class, remap = false)
public abstract class ParCoolExhaustionSprintMixin {
    @WrapOperation(
            method = "onTick$doPostProcessInClient",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/alrex/parcool/common/action/BehaviorEnforcer;addMarkerCancellingSprint(Lcom/alrex/parcool/common/action/BehaviorEnforcer$ID;Lcom/alrex/parcool/common/action/BehaviorEnforcer$Marker;)V"))
    private void blockfield$evictStaleExhaustionMarker(
            BehaviorEnforcer enforcer,
            BehaviorEnforcer.ID id,
            BehaviorEnforcer.Marker marker,
            Operation<Void> original,
            @Local LocalPlayer owner) {
        BehaviorEnforcer.Marker guarded =
                () ->
                        BlockfieldClientBridges.host()
                                .keepExhaustionMarker(
                                        owner, Minecraft.getInstance().player, marker::remain);
        original.call(enforcer, id, guarded);
    }
}
