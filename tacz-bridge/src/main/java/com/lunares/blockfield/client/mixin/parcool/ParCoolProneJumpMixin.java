package com.lunares.blockfield.client.mixin.parcool;

import com.alrex.parcool.config.ParCoolConfig;
import com.lunares.blockfield.common.combat.ParCoolCombatRestrictions;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks jumping while actively crawling in ParCool when {@code EnableCrawlInAir} is disabled,
 * preventing prone dolphin-hopping.
 */
@Mixin(Player.class)
public abstract class ParCoolProneJumpMixin {
    @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
    private void blockfield$blockProneJump(CallbackInfo ci) {
        Player player = (Player) (Object) this;
        if (!player.isLocalPlayer()) return;
        if (!Boolean.TRUE.equals(ParCoolConfig.Client.Booleans.EnableCrawlInAir.get())
                && ParCoolCombatRestrictions.isCrawling(player)) {
            ci.cancel();
        }
    }
}
