package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "com.tacz.guns.client.input.ShootKey", remap = false)
public abstract class ShootKeyBufferMixin {
    @Shadow @Final private static KeyMapping SHOOT_KEY;
    @Shadow private static boolean controllerShootDown;

    @WrapMethod(method = "autoShoot", remap = false)
    private static void blockfield$pollTrigger(
            Minecraft mc, boolean isPhaseEnd, Operation<Void> original) {
        if (!isPhaseEnd) {
            original.call(mc, false);
            return;
        }
        long nowNs = System.nanoTime();
        BlockfieldClientBridges.host()
                .pollTaczInputBuffer(
                        mc,
                        SHOOT_KEY.isDown() || controllerShootDown,
                        nowNs,
                        () -> original.call(mc, true));
    }

    @WrapOperation(
            method = "autoShoot",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/client/gameplay/IClientPlayerGunOperator;chargeShoot(Z)Z"),
            remap = false)
    private static boolean blockfield$replayTap(
            IClientPlayerGunOperator operator, boolean start, Operation<Boolean> original) {
        if (!start && BlockfieldClientBridges.host().shouldReplayTaczInputBuffer()) {
            var stack = Minecraft.getInstance().player.getMainHandItem();
            IGun gun = IGun.getIGunOrNull(stack);
            var index = TimelessAPI.getClientGunIndex(gun.getGunId(stack)).orElse(null);
            // Charge weapons still require their real hold/release gesture.
            if (index != null && index.getGunData().getChargeData(gun.getFireMode(stack)) == null) {
                // Keep TaCZ's isShootDown false so its semi-auto latch resets after this replay.
                return original.call(operator, true);
            }
            BlockfieldClientBridges.host().clearTaczInputBuffer();
        }
        return original.call(operator, start);
    }
}
