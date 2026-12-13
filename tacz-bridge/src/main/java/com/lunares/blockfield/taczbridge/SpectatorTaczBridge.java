package com.lunares.blockfield.taczbridge;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.bridge.ClientTaczBridge;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.event.common.GunFireEvent;
import com.tacz.guns.api.event.common.GunReloadEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.animation.statemachine.GunAnimationConstant;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.client.resource.index.ClientGunIndex;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.util.AttachmentDataUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

/**
 * TaCZ bridge for first-person teammate spectating. Lives in {@code client.render} (not {@code
 * client.tacz}) to satisfy {@code TaczMixinPackageGuardTest}.
 */
public final class SpectatorTaczBridge {
    private static int lastTargetId = -1;
    private static int lastGunHash = 0;
    private static boolean lastBolting = false;
    private static boolean lastReloading = false;

    private SpectatorTaczBridge() {}

    public static void register() {
        GunFireEvent.CALLBACK.register(
                event -> {
                    if (!event.getLogicalSide().isClient()) return;
                    AbstractClientPlayer target =
                            BlockfieldClientBridges.host()
                                    .spectatorWatchedPlayer(Minecraft.getInstance());
                    if (target == null || !target.equals(event.getShooter())) return;
                    triggerAnimation(target.getMainHandItem(), GunAnimationConstant.INPUT_SHOOT);
                });
        GunReloadEvent.CALLBACK.register(
                event -> {
                    if (!event.getLogicalSide().isClient()) return;
                    AbstractClientPlayer target =
                            BlockfieldClientBridges.host()
                                    .spectatorWatchedPlayer(Minecraft.getInstance());
                    if (target == null || !target.equals(event.getEntity())) return;
                    triggerAnimation(target.getMainHandItem(), GunAnimationConstant.INPUT_RELOAD);
                });
    }

    public static int gunKey(ItemStack stack) {
        IGun gun = IGun.getIGunOrNull(stack);
        return gun == null ? 0 : gun.getGunId(stack).hashCode();
    }

    public static boolean isLocalAiming(LocalPlayer player) {
        if (!IGun.mainHandHoldGun(player)) return false;
        return IClientPlayerGunOperator.fromLocalPlayer(player).isAim();
    }

    public static boolean isTargetAiming(AbstractClientPlayer target) {
        if (target == null || !IGun.mainHandHoldGun(target)) return false;
        IGunOperator op = IGunOperator.fromLivingEntity(target);
        return op != null && (op.getSynIsAiming() || op.getSynAimingProgress() > 0.05f);
    }

    public static float targetAimProgress(AbstractClientPlayer target) {
        if (target == null || !IGun.mainHandHoldGun(target)) return 0f;
        IGunOperator op = IGunOperator.fromLivingEntity(target);
        return op == null ? 0f : Mth.clamp(op.getSynAimingProgress(), 0f, 1f);
    }

    /**
     * Mirrors the watched teammate's synced ADS state into the local TaCZ data holder so first-
     * person gun positioning, iron/optic scope views, and Lua animation scripts follow the target.
     */
    public static void tickSpectatorAim(LocalPlayerDataHolder data, AbstractClientPlayer target) {
        ItemStack held = target.getMainHandItem();
        if (!(held.getItem() instanceof IGun)) {
            data.clientIsAiming = false;
            data.clientAimingProgress = 0f;
            LocalPlayerDataHolder.oldAimingProgress = 0f;
            return;
        }
        IGunOperator op = IGunOperator.fromLivingEntity(target);
        boolean aiming = op != null && op.getSynIsAiming();
        float progress = op == null ? 0f : Mth.clamp(op.getSynAimingProgress(), 0f, 1f);
        LocalPlayerDataHolder.oldAimingProgress = data.clientAimingProgress;
        data.clientIsAiming = aiming;
        data.clientAimingProgress = progress;
        data.clientAimingTimestamp = System.currentTimeMillis();
    }

    public static void onClientTick(Minecraft mc) {
        AbstractClientPlayer target = BlockfieldClientBridges.host().spectatorWatchedPlayer(mc);
        if (target == null) {
            lastTargetId = -1;
            lastGunHash = 0;
            lastBolting = false;
            lastReloading = false;
            return;
        }
        ItemStack held = target.getMainHandItem();
        int gunHash = gunKey(held);
        if (target.getId() != lastTargetId || gunHash != lastGunHash) {
            lastTargetId = target.getId();
            lastGunHash = gunHash;
            lastBolting = false;
            lastReloading = false;
            if (gunHash != 0) {
                triggerAnimation(held, GunAnimationConstant.INPUT_DRAW);
            }
            return;
        }
        if (gunHash == 0) return;
        IGunOperator op = IGunOperator.fromLivingEntity(target);
        if (op == null) return;
        boolean bolting = op.getSynIsBolting();
        if (bolting && !lastBolting) {
            triggerAnimation(held, GunAnimationConstant.INPUT_BOLT);
        }
        lastBolting = bolting;
        boolean reloading = op.getSynReloadState().getStateType().isReloading();
        if (reloading && !lastReloading) {
            triggerAnimation(held, GunAnimationConstant.INPUT_RELOAD);
        }
        lastReloading = reloading;
    }

    /** Reads live magazine & fire-mode state from a remote teammate's synced held gun stack. */
    public static ClientTaczBridge.SpectatorGunAmmo readGunAmmo(
            AbstractClientPlayer target, int reserveFromServer) {
        if (target == null) return null;
        ItemStack held = target.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(held);
        if (gun == null) return null;
        var data =
                TimelessAPI.getClientGunIndex(gun.getGunId(held))
                        .map(ClientGunIndex::getGunData)
                        .orElse(null);
        if (data == null) return null;
        int chamber = data.getBolt() != Bolt.OPEN_BOLT && gun.hasBulletInBarrel(held) ? 1 : 0;
        int loaded = gun.getCurrentAmmoCount(held) + chamber;
        int mag = AttachmentDataUtils.getAmmoCountWithAttachment(held, data);
        IGunOperator op = IGunOperator.fromLivingEntity(target);
        boolean reloading = op != null && op.getSynReloadState().getStateType().isReloading();
        return new ClientTaczBridge.SpectatorGunAmmo(loaded, mag, reserveFromServer, reloading);
    }

    private static void triggerAnimation(ItemStack stack, String input) {
        if (stack == null || stack.isEmpty() || IGun.getIGunOrNull(stack) == null) return;
        TimelessAPI.getGunDisplay(stack)
                .map(GunDisplayInstance::getAnimationStateMachine)
                .ifPresent(
                        machine -> {
                            if (machine.isInitialized()) {
                                machine.trigger(input);
                            }
                        });
    }
}
