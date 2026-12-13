package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces TaCZ's 250 ms {@code clientStateLock} timeout and raw server-synced draw/reload checks
 * on protocol 16+ servers with {@link TaczWeaponReady#isStateLocked(long, boolean)}: prevents both
 * premature unlock at RTT &gt;= 250 ms (ghost reloads) and multi-second stall freezes.
 */
@Mixin(value = LocalPlayerDataHolder.class, remap = false)
public abstract class LocalPlayerDataHolderMixin {
    @Shadow @Final private LocalPlayer player;
    @Shadow public volatile boolean clientStateLock;
    @Shadow public Predicate<IGunOperator> lockedCondition;

    @Inject(method = "tickStateLock", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$tickReadyStateLock(CallbackInfo ci) {
        if (!TaczWeaponReady.serverSupportsReady()) return;
        boolean synMelee = IGunOperator.fromLivingEntity(player).getSynMeleeCoolDown() > 0L;
        this.lockedCondition = null;
        this.clientStateLock = TaczWeaponReady.isStateLocked(System.nanoTime(), synMelee);
        ci.cancel();
    }
}
