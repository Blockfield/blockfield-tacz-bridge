package com.lunares.blockfield.client.mixin.parcool;

import com.alrex.parcool.common.action.impl.Crawl;
import com.alrex.parcool.common.attachment.common.Parkourability;
import com.alrex.parcool.config.ParCoolConfig;
import com.lunares.blockfield.common.combat.ParCoolCombatRestrictions;
import java.nio.ByteBuffer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Enforces strict raw {@code onGround} for ParCool {@link Crawl} start and continuation whenever
 * {@code EnableCrawlInAir} is false, preventing coyote-time ticks off a ledge from allowing mid-air
 * crawling.
 */
@Mixin(value = Crawl.class, remap = false)
public abstract class ParCoolCrawlGroundMixin {
    @Shadow public boolean toggleStatus;

    @Inject(method = "canStart", at = @At("RETURN"), cancellable = true, require = 1)
    private void blockfield$strictGroundStart(
            Player player,
            Parkourability parkourability,
            ByteBuffer startInfo,
            CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())
                && !Boolean.TRUE.equals(ParCoolConfig.Client.Booleans.EnableCrawlInAir.get())
                && !ParCoolCombatRestrictions.rawOnGround(player)) {
            this.toggleStatus = false;
            cir.setReturnValue(Boolean.FALSE);
        }
    }

    @Inject(method = "canContinue", at = @At("RETURN"), cancellable = true, require = 1)
    private void blockfield$strictGroundContinue(
            Player player, Parkourability parkourability, CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())
                && !Boolean.TRUE.equals(ParCoolConfig.Client.Booleans.EnableCrawlInAir.get())
                && !ParCoolCombatRestrictions.rawOnGround(player)) {
            this.toggleStatus = false;
            cir.setReturnValue(Boolean.FALSE);
        }
    }
}
