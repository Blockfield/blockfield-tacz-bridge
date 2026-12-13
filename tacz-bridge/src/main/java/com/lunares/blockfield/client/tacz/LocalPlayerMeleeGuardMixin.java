package com.lunares.blockfield.client.tacz;

import com.tacz.guns.client.gameplay.LocalPlayerMelee;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Enforces Blockfield's knife-only melee policy on the client ({@code backlog:blockfield#205} stage
 * 3): server already cancels {@code GunMeleeEvent} in {@code KnifeTaczEvents}, so cancelling {@code
 * LocalPlayerMelee.melee()} at {@code HEAD} prevents phantom melee animations, sounds, 250 ms
 * {@code clientStateLock} stalls, and wasted {@code ClientMessagePlayerMelee} packets.
 */
@Mixin(value = LocalPlayerMelee.class, priority = 500, remap = false)
public abstract class LocalPlayerMeleeGuardMixin {
    @Inject(method = "melee", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$disableGunMelee(CallbackInfo ci) {
        ci.cancel();
    }
}
