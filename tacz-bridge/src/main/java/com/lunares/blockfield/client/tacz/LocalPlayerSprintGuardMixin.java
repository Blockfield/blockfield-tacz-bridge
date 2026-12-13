package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.client.gameplay.LocalPlayerSprint;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Prevents stale server-synced {@code synReloadState} from locking sprint inside TaCZ's {@code
 * LocalPlayerSprint.getProcessedSprintStatus} after local reload completes across a network stall.
 */
@Mixin(value = LocalPlayerSprint.class, remap = false)
public abstract class LocalPlayerSprintGuardMixin {
    @WrapOperation(
            method = "getProcessedSprintStatus",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/entity/IGunOperator;getSynReloadState()Lcom/tacz/guns/api/entity/ReloadState;"),
            remap = false)
    private ReloadState blockfield$readyReloadStateForSprint(
            IGunOperator op, Operation<ReloadState> original) {
        ReloadState synced = original.call(op);
        if (!TaczWeaponReady.serverSupportsReady()) return synced;
        boolean synReloading = synced != null && synced.getStateType().isReloading();
        if (TaczWeaponReady.isReloadingForSprint(System.nanoTime(), synReloading)) {
            return synReloading ? synced : TaczWeaponReady.LOCAL_RELOADING_STATE;
        }
        return TaczWeaponReady.NOT_RELOADING_STATE;
    }
}
