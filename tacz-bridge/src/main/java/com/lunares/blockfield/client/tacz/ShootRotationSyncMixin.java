package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The TACZ server fires along the rotation of the last movement packet, while the client sends the
 * shot from its scheduler thread as soon as the button fires: the aim of this very frame reaches
 * the server only with the next client tick. A shot right after turning onto a moving enemy went
 * out up to a tick (plus the scheduler delay) behind the crosshair. The shot plan carries the
 * fire-frame rotation so the Rot packet and the combat ticket both describe the original aim.
 *
 * <p>TaCZ bf14 sends only on round zero. Its remaining burst iterations run local effects.
 */
@Mixin(targets = "com.tacz.guns.client.gameplay.LocalPlayerShoot", remap = false)
public abstract class ShootRotationSyncMixin {
    @Shadow @Final private LocalPlayer player;

    @WrapOperation(
            method = "lambda$doShoot$2",
            remap = false,
            at =
                    @At(
                            value = "INVOKE",
                            remap = true,
                            target =
                                    "Lnet/fabricmc/fabric/api/client/networking/v1/ClientPlayNetworking;send(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;)V"))
    private void blockfield$sendAimWithShot(
            CustomPacketPayload payload,
            Operation<Void> original,
            @Local(argsOnly = true) AtomicInteger count) {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection == null) {
            original.call(payload);
            return;
        }
        var plan = TaczWeaponReady.activeScheduledShotPlan(count);
        long nowNs = System.nanoTime();
        BlockfieldClientBridges.host()
                .sendShotView(
                        connection,
                        plan == null ? null : plan.fireFrame(),
                        count.get(),
                        player,
                        nowNs,
                        () -> original.call(payload));
    }
}
