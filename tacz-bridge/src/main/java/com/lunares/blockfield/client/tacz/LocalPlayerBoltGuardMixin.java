package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents {@code LocalPlayerBolt.bolt()} (both auto-bolt and manual trigger) from firing while
 * shoot cadence or draw is still running — server {@code LivingEntityBolt.bolt()} silently drops
 * {@code ClientMessagePlayerBoltGun} when {@code getShootCoolDown() != 0}, which otherwise leaves
 * {@code data.isBolting = true} deadlocked until switch.
 */
@Mixin(targets = "com.tacz.guns.client.gameplay.LocalPlayerBolt", remap = false)
public abstract class LocalPlayerBoltGuardMixin {
    @Shadow @Final private LocalPlayerDataHolder data;

    @Unique private boolean blockfield$wasBolting;

    @Inject(method = "bolt", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$deferBoltUntilCadenceReady(CallbackInfo ci) {
        blockfield$wasBolting = data.isBolting;
        if (!data.isBolting && TaczWeaponReady.shouldDeferBolt(System.nanoTime())) {
            ci.cancel();
        }
    }

    @Inject(method = "bolt", at = @At("RETURN"), remap = false)
    private void blockfield$noteBoltStarted(CallbackInfo ci) {
        if (!blockfield$wasBolting && data.isBolting) {
            TaczWeaponReady.onBoltStarted(System.nanoTime());
        }
    }
}
