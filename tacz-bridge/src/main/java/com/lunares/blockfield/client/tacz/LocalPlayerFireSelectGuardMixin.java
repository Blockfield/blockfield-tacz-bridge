package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.gameplay.LocalPlayerFireSelect;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client-side TaCZ fire-mode switch readiness ({@code backlog:blockfield#205} stage 3): allows
 * pressing {@code G} during shoot cadence cooldown, queues switches pressed during draw/reload/
 * bolt or while a scheduled shot has not yet sent {@code ClientMessagePlayerShoot}, and records the
 * predicted {@link FireMode} so delayed {@code SetSlotPacket}s never revert the HUD/weapon mode.
 */
@Mixin(value = LocalPlayerFireSelect.class, priority = 1500, remap = false)
public abstract class LocalPlayerFireSelectGuardMixin {
    @Shadow @Final private LocalPlayer player;
    @Unique private FireMode blockfield$modeBefore;

    @Inject(method = "fireSelect", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$gateOrQueueFireSelect(CallbackInfo ci) {
        blockfield$modeBefore = null;
        long nowNs = System.nanoTime();
        TaczWeaponReady.observeHeldGun(player, nowNs);
        if (!TaczWeaponReady.serverSupportsReady()) return;
        ItemStack hand = player.getMainHandItem();
        if (!(hand.getItem() instanceof IGun iGun)) return;
        blockfield$modeBefore = iGun.getFireMode(hand);
        boolean synMelee = IGunOperator.fromLivingEntity(player).getSynMeleeCoolDown() > 0L;
        if (TaczWeaponReady.shouldQueueFireSelect(nowNs, synMelee)) {
            int modeCount =
                    TimelessAPI.getCommonGunIndex(iGun.getGunId(hand))
                            .map(idx -> idx.getGunData().getFireModeSet().size())
                            .orElse(0);
            if (modeCount != 1) {
                TaczWeaponReady.queuePendingFireSelect(nowNs, modeCount);
            }
            ci.cancel();
        }
    }

    @WrapOperation(
            method = "fireSelect",
            at =
                    @At(
                            value = "FIELD",
                            target =
                                    "Lcom/tacz/guns/client/gameplay/LocalPlayerDataHolder;clientStateLock:Z",
                            opcode = Opcodes.GETFIELD),
            remap = false)
    private boolean blockfield$allowFireSelectDuringCadence(
            LocalPlayerDataHolder instance, Operation<Boolean> original) {
        if (TaczWeaponReady.serverSupportsReady()) {
            return false;
        }
        return original.call(instance);
    }

    @Inject(method = "fireSelect", at = @At("RETURN"), remap = false)
    private void blockfield$recordPredictedFireMode(CallbackInfo ci) {
        if (!TaczWeaponReady.serverSupportsReady()) return;
        ItemStack hand = player.getMainHandItem();
        if (!(hand.getItem() instanceof IGun iGun)) return;
        FireMode after = iGun.getFireMode(hand);
        if (after != null && after != blockfield$modeBefore) {
            TaczWeaponReady.onLocalFireSelect(after, hand, System.nanoTime());
        }
        blockfield$modeBefore = null;
    }
}
