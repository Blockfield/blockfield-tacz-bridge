package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.client.particle.BulletHoleParticle;
import com.tacz.guns.particles.BulletHoleOption;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A bullet stopped by an invisible copycat (barrier material) must leave nothing behind: the decal
 * samples the copycat texture, which for an invisible material is the missing-texture sprite, so it
 * floats in mid-air for the whole particle lifetime.
 */
@Mixin(value = BulletHoleParticle.Provider.class, remap = false)
public abstract class BulletHoleCopycatMixin {
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$noDecalOnInvisibleCopycat(
            BulletHoleOption option,
            ClientLevel world,
            double x,
            double y,
            double z,
            double xSpeed,
            double ySpeed,
            double zSpeed,
            CallbackInfoReturnable<BulletHoleParticle> cir) {
        if (option != null
                && world != null
                && BlockfieldClientBridges.host().isInvisibleCopycat(world, option.getPos())) {
            cir.setReturnValue(null);
        }
    }
}
