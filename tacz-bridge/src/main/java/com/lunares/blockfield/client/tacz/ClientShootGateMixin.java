package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lunares.blockfield.client.combat.FirstShotDrawGuard;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.bridge.ClientBridgeHost;
import com.lunares.blockfield.common.combat.TaczWeaponReadyGate;
import com.lunares.blockfield.network.packet.WeaponReadyRequestC2SPacket;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.client.sound.SoundPlayManager;
import com.tacz.guns.network.message.ClientMessagePlayerShoot;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-side gates in front of TaCZ shooting: an open tablet / ground-medkit treatment, the first
 * shot after a draw (FirstShotDrawGuard), and server-authoritative fire readiness / cadence /
 * ammo+bolt reconciliation ({@link TaczWeaponReady}). Гасим именно клиентский запрос: TACZ читает
 * кнопку с сырого ввода GLFW, а сервер стреляет только по пакету клиента — без запроса не будет ни
 * выстрела, ни «призрачного» предсказания.
 */
@Mixin(targets = "com.tacz.guns.client.gameplay.LocalPlayerShoot", remap = false)
public abstract class ClientShootGateMixin {

    @Shadow @Final private LocalPlayer player;
    @Shadow @Final private LocalPlayerDataHolder data;

    @Inject(method = "shoot", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$gateShoot(CallbackInfoReturnable<ShootResult> cir) {
        if (BlockfieldClientBridges.host().attacksBlocked(player)) {
            cir.setReturnValue(ShootResult.UNKNOWN_FAIL);
            return;
        }
        long nowNs = System.nanoTime();
        TaczWeaponReady.observeHeldGun(player, nowNs);
        TaczWeaponReady.clearPendingReload();
        // On protocol 16+, TaczWeaponReady owns draw/reload prediction without blocking on stale
        // server-synced synDrawCoolDown across stalls or high RTT. Protocol 10-15 keeps
        // FirstShotDrawGuard.shouldBlockShoot.
        long synDraw = synDrawCoolDown();
        if (!TaczWeaponReady.serverSupportsReady()) {
            if (FirstShotDrawGuard.shouldBlockShoot(nowNs, synDraw)) {
                cir.setReturnValue(ShootResult.IS_DRAWING);
                return;
            }
        } else {
            FirstShotDrawGuard.sampleSyncedDraw(nowNs, synDraw);
        }
        ItemStack mainHand = player.getMainHandItem();
        IGun iGun = IGun.getIGunOrNull(mainHand);
        if (iGun != null) {
            var indexOpt = TimelessAPI.getClientGunIndex(iGun.getGunId(mainHand));
            if (indexOpt.isPresent()) {
                GunData gunData = indexOpt.get().getGunData();
                boolean openBolt = gunData.getBolt() == Bolt.OPEN_BOLT;
                boolean useInventoryAmmo = iGun.useInventoryAmmo(mainHand);
                boolean consumesAmmo = IGunOperator.fromLivingEntity(player).consumesAmmoOrNot();
                ShootResult gate =
                        TaczWeaponReady.preFireGate(
                                nowNs, openBolt, useInventoryAmmo, consumesAmmo);
                if (gate != null) {
                    if (gate == ShootResult.NEED_BOLT && !TaczWeaponReady.shouldDeferBolt(nowNs)) {
                        IClientPlayerGunOperator.fromLocalPlayer(player).bolt();
                    } else if (gate == ShootResult.NO_AMMO) {
                        GunDisplayInstance display =
                                TimelessAPI.getGunDisplay(mainHand).orElse(null);
                        if (display != null) {
                            SoundPlayManager.playDryFireSound(player, display);
                        }
                    }
                    cir.setReturnValue(gate);
                    return;
                }
            }
        }
        if (TaczWeaponReady.serverSupportsReady()) {
            boolean synMelee = IGunOperator.fromLivingEntity(player).getSynMeleeCoolDown() > 0L;
            if (!TaczWeaponReady.isReloadBlockedByStateLock(nowNs, synMelee)) {
                data.clientStateLock = false;
                data.lockedCondition = null;
            }
        }
        // A real press that is not held supersedes any queued tap: the player is shooting
        // normally, so the old tap must never fire later.
        FirstShotDrawGuard.dropQueuedTap();
    }

    @WrapMethod(method = "shoot", remap = false)
    private ShootResult blockfield$observeShot(Operation<ShootResult> original) {
        ShootResult result = original.call();
        BlockfieldClientBridges.host()
                .observeTaczShootBusy(
                        result == ShootResult.IS_DRAWING
                                || result == ShootResult.IS_RELOADING
                                || result == ShootResult.IS_BOLTING
                                || result == ShootResult.COOL_DOWN);
        if (result == ShootResult.IS_DRAWING) {
            blockfield$drawRefusal();
        } else if (result == ShootResult.SUCCESS
                || result == ShootResult.NO_AMMO
                || result == ShootResult.UNKNOWN_FAIL) {
            FirstShotDrawGuard.dropQueuedTap();
        }
        return result;
    }

    @Inject(method = "chargeShoot", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$gateChargeShoot(boolean start, CallbackInfoReturnable<Boolean> cir) {
        if (BlockfieldClientBridges.host().attacksBlocked(player)) {
            BlockfieldClientBridges.host().clearTaczInputBuffer();
            FirstShotDrawGuard.noteAttacksBlocked();
            cir.setReturnValue(false);
            return;
        }
        long nowNs = System.nanoTime();
        if (start) {
            TaczWeaponReady.observeHeldGun(player, nowNs);
        }
        // Only a real press (trigger down) queues a replay. Idle per-tick polls with a released
        // trigger must not queue a shot the user never asked for; they fall through without
        // touching the queued tap. A real press that is not held supersedes it instead.
        if (start) {
            TaczWeaponReady.clearPendingReload();
            long synDraw = synDrawCoolDown();
            boolean drawBlocked;
            if (TaczWeaponReady.serverSupportsReady()) {
                FirstShotDrawGuard.sampleSyncedDraw(nowNs, synDraw);
                drawBlocked = TaczWeaponReady.isDrawing(nowNs);
            } else {
                drawBlocked = FirstShotDrawGuard.shouldBlockShoot(nowNs, synDraw);
            }
            if (drawBlocked) {
                BlockfieldClientBridges.host().observeTaczShootBusy(true);
                blockfield$drawRefusal();
                cir.setReturnValue(false);
            } else {
                FirstShotDrawGuard.dropQueuedTap();
            }
        }
    }

    @Unique
    private void blockfield$drawRefusal() {
        // Direct operator callers (including the stand's tacz shoot) keep their draw replay.
        if (BlockfieldClientBridges.host().isTaczInputBufferPolling())
            FirstShotDrawGuard.dropQueuedTap();
        else
            FirstShotDrawGuard.noteFireAttempt(
                    clientTick(),
                    BlockfieldClientBridges.host().isTabletFreshDeploy(System.nanoTime()));
    }

    @WrapOperation(
            method = "preCheck",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/entity/IGunOperator;getSynDrawCoolDown()J"),
            remap = false)
    private long blockfield$preCheckDrawCoolDown(IGunOperator op, Operation<Long> original) {
        if (!TaczWeaponReady.serverSupportsReady()) {
            return original.call(op);
        }
        return TaczWeaponReady.isDrawing(System.nanoTime()) ? 1L : 0L;
    }

    @WrapOperation(
            method = "preCheck",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/entity/IGunOperator;getSynReloadState()Lcom/tacz/guns/api/entity/ReloadState;"),
            remap = false)
    private ReloadState blockfield$preCheckReloadState(
            IGunOperator op, Operation<ReloadState> original) {
        return TaczWeaponReady.localReloadStateOrFallback(System.nanoTime(), original.call(op));
    }

    @Inject(method = "getCoolDown", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$authoritativeCoolDown(
            IGun iGun, ItemStack mainHandItem, GunData gunData, CallbackInfoReturnable<Long> cir) {
        long rem = TaczWeaponReady.remainingCadenceMs(System.nanoTime());
        if (rem >= 0L) {
            cir.setReturnValue(rem);
        }
    }

    @Inject(method = "doShoot", at = @At("HEAD"), remap = false)
    private void blockfield$captureScheduledShot(
            GunDisplayInstance display,
            IGun iGun,
            ItemStack mainHandItem,
            GunData gunData,
            long coolDown,
            float chargeProgress,
            CallbackInfo ci) {
        long nowNs = System.nanoTime();
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true);
        ClientBridgeHost.ShotFrame fireFrame =
                BlockfieldClientBridges.host()
                        .captureFireFrame(player, player.getEyePosition(partial), nowNs);
        FireMode fireMode = iGun.getFireMode(mainHandItem);
        boolean burstFireMode = fireMode == FireMode.BURST;
        Bolt boltType = gunData.getBolt();
        boolean manualBolt =
                TaczWeaponReadyGate.isManualBoltActive(
                        boltType == Bolt.MANUAL_ACTION, burstFireMode, gunData.getScript() != null);
        boolean openBolt = boltType == Bolt.OPEN_BOLT;
        boolean consumesAmmo = IGunOperator.fromLivingEntity(player).consumesAmmoOrNot();
        boolean useInventoryAmmo = iGun.useInventoryAmmo(mainHandItem);
        int burstCount = burstFireMode ? gunData.getBurstData().getCount() : 1;
        int avail;
        if (!consumesAmmo) {
            avail = burstCount;
        } else if (useInventoryAmmo) {
            int invAmmo = blockfield$inventoryAmmoCount(player, iGun, mainHandItem);
            avail =
                    blockfield$addAmmoClamped(
                            invAmmo, !openBolt && iGun.hasBulletInBarrel(mainHandItem) ? 1 : 0);
        } else {
            int localAmmo =
                    iGun.getCurrentAmmoCount(mainHandItem)
                            + (!openBolt && iGun.hasBulletInBarrel(mainHandItem) ? 1 : 0);
            avail = TaczWeaponReady.predictedAvailableAmmo(openBolt, localAmmo);
        }
        int rounds = Math.min(avail, burstCount);
        int ammoCost =
                TaczWeaponReadyGate.shotAmmoCost(
                        consumesAmmo,
                        rounds,
                        avail,
                        burstFireMode,
                        gunData.getScript() != null ? gunData.getScript().toString() : null);
        long intervalMs =
                burstFireMode
                        ? TaczWeaponReadyGate.fireIntervalMs(
                                0L, true, gunData.getBurstData().getMinInterval())
                        : TaczWeaponReadyGate.fireIntervalMs(
                                gunData.getShootInterval(player, fireMode, mainHandItem),
                                false,
                                0.0);
        TaczWeaponReady.ScheduledShotPlan plan =
                new TaczWeaponReady.ScheduledShotPlan(
                        TaczWeaponReady.activeGunSeq(),
                        intervalMs,
                        rounds,
                        ammoCost,
                        manualBolt,
                        fireMode,
                        new AtomicBoolean(false),
                        new AtomicBoolean(false),
                        fireFrame);
        TaczWeaponReady.beginScheduledShot(nowNs);
        TaczWeaponReady.enqueueScheduledShotPlan(plan);
    }

    /**
     * TaCZ {@code LocalPlayerShoot.doShoot} checks {@code iGun.getCurrentAmmoCount} without
     * checking {@code useInventoryAmmo}. For {@code FeedType.INVENTORY} guns (e.g. minigun), server
     * {@code HeatAmount} {@code SetSlotPacket} updates reset client {@code GunCurrentAmmoCount} to
     * 0 until the next 50 ms HUD refresh, making {@code maxCount = 0} silently drop legit shots.
     */
    @WrapOperation(
            method = "doShoot",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/item/IGun;getCurrentAmmoCount(Lnet/minecraft/world/item/ItemStack;)I",
                            remap = true),
            remap = false)
    private int blockfield$doShootAmmoCount(
            IGun iGun, ItemStack mainHandItem, Operation<Integer> original) {
        if (!iGun.useInventoryAmmo(mainHandItem)) {
            return original.call(iGun, mainHandItem);
        }
        return blockfield$inventoryAmmoCount(player, iGun, mainHandItem);
    }

    @Redirect(
            method = "doShoot",
            at = @At(value = "NEW", target = "java/util/concurrent/atomic/AtomicInteger"),
            remap = false)
    private AtomicInteger blockfield$bindScheduledShotToken(int initialValue) {
        AtomicInteger token = new AtomicInteger(initialValue);
        TaczWeaponReady.bindScheduledShotPlan(token);
        return token;
    }

    @Inject(method = "lambda$doShoot$2", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$capScheduledRounds(
            AtomicInteger count,
            GunData gunData,
            IGun iGun,
            ItemStack mainHandItem,
            int maxCount,
            float chargeProgress,
            GunDisplayInstance display,
            CallbackInfo ci) {
        int current = count.get();
        if (current == 0) {
            return;
        }
        TaczWeaponReady.ScheduledShotPlan plan = TaczWeaponReady.activeScheduledShotPlan(count);
        if (plan != null && (plan.aborted().get() || current >= plan.rounds())) {
            // Advance count to maxCount so TaCZ's own check cancels the ScheduledFuture cleanly.
            count.set(maxCount);
            TaczWeaponReady.releaseScheduledShot(plan);
            TaczWeaponReady.clearScheduledShotPlan(count);
        } else if (current >= maxCount) {
            TaczWeaponReady.releaseScheduledShot(plan);
            TaczWeaponReady.clearScheduledShotPlan(count);
        }
    }

    @Inject(
            method = "lambda$doShoot$2",
            at =
                    @At(
                            value = "FIELD",
                            target =
                                    "Lcom/tacz/guns/client/gameplay/LocalPlayerDataHolder;clientLastShootTimestamp:J",
                            opcode = Opcodes.PUTFIELD),
            cancellable = true,
            remap = false)
    private void blockfield$commitAndTagShot(
            AtomicInteger count,
            GunData gunData,
            IGun iGun,
            ItemStack mainHandItem,
            int maxCount,
            float chargeProgress,
            GunDisplayInstance display,
            CallbackInfo ci) {
        TaczWeaponReady.ScheduledShotPlan plan = TaczWeaponReady.activeScheduledShotPlan(count);
        if (plan == null || plan.rounds() <= 0) {
            if (plan != null) {
                plan.aborted().set(true);
                TaczWeaponReady.releaseScheduledShot(plan);
            }
            count.set(maxCount);
            TaczWeaponReady.clearScheduledShotPlan(count);
            ci.cancel();
            return;
        }
        long waitNs = TaczWeaponReady.earlyWakeupWaitNs(System.nanoTime());
        if (waitNs > 0L) {
            LockSupport.parkNanos(waitNs);
        }
        long commitNowNs = System.nanoTime();
        int shotSeq =
                TaczWeaponReady.tryCommitScheduledShot(
                        commitNowNs,
                        plan.gunSeq(),
                        plan.intervalMs(),
                        plan.ammoCost(),
                        plan.manualBolt());
        if (shotSeq < 0) {
            plan.aborted().set(true);
            TaczWeaponReady.releaseScheduledShot(plan);
            count.set(maxCount);
            TaczWeaponReady.clearScheduledShotPlan(count);
            ci.cancel();
            return;
        }
        if (shotSeq > 0 && TaczWeaponReady.serverSupportsReady()) {
            int shotFlags =
                    TaczWeaponReady.buildShotFlags(
                            plan.fireMode(), TaczWeaponReady.isLocalAimReady(commitNowNs));
            ClientPlayNetworking.send(new WeaponReadyRequestC2SPacket(shotSeq, true, shotFlags));
        }
    }

    @Inject(method = "lambda$doShoot$2", at = @At("RETURN"), remap = false)
    private void blockfield$releaseScheduledShotOnReturn(
            AtomicInteger count,
            GunData gunData,
            IGun iGun,
            ItemStack mainHandItem,
            int maxCount,
            float chargeProgress,
            GunDisplayInstance display,
            CallbackInfo ci) {
        TaczWeaponReady.ScheduledShotPlan plan = TaczWeaponReady.activeScheduledShotPlan(count);
        if (plan != null) {
            TaczWeaponReady.releaseScheduledShot(plan);
        }
    }

    @Redirect(
            method = "lambda$doShoot$2",
            at =
                    @At(
                            value = "NEW",
                            target = "com/tacz/guns/network/message/ClientMessagePlayerShoot"),
            remap = false)
    private ClientMessagePlayerShoot blockfield$monotonicShootPacket(
            long timestamp, float chargeProgress) {
        long wireTs = TaczWeaponReady.monotonicWireTimestamp(System.nanoTime(), timestamp);
        return new ClientMessagePlayerShoot(wireTs, chargeProgress);
    }

    @Unique
    private static int blockfield$inventoryAmmoCount(
            LocalPlayer player, IGun iGun, ItemStack mainHandItem) {
        if (player == null || iGun == null || mainHandItem == null) {
            return 0;
        }
        IGunOperator op = IGunOperator.fromLivingEntity(player);
        if (op != null && !op.needCheckAmmo()) {
            return Integer.MAX_VALUE - 1;
        }
        if (iGun.useDummyAmmo(mainHandItem)) {
            return Math.max(
                    0, Math.min(Integer.MAX_VALUE - 1, iGun.getDummyAmmoAmount(mainHandItem)));
        }
        Inventory inventory = player.getInventory();
        if (inventory == null) {
            return 0;
        }
        int total = 0;
        int size = inventory.getContainerSize();
        for (int i = 0; i < size; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || stack.isEmpty()) continue;
            if (stack.getItem() instanceof IAmmo ammo && ammo.isAmmoOfGun(mainHandItem, stack)) {
                total = blockfield$addAmmoClamped(total, stack.getCount());
            } else if (stack.getItem() instanceof IAmmoBox box
                    && box.isAmmoBoxOfGun(mainHandItem, stack)) {
                if (box.isAllTypeCreative(stack) || box.isCreative(stack)) {
                    return Integer.MAX_VALUE - 1;
                }
                total = blockfield$addAmmoClamped(total, box.getAmmoCount(stack));
            }
        }
        return total;
    }

    @Unique
    private static int blockfield$addAmmoClamped(int current, int delta) {
        if (delta <= 0) return current;
        int max = Integer.MAX_VALUE - 1;
        return current >= max - delta ? max : current + delta;
    }

    private static long synDrawCoolDown() {
        var player = Minecraft.getInstance().player;
        if (player == null) return 0;
        return IGunOperator.fromLivingEntity(player).getSynDrawCoolDown();
    }

    /** Vanilla client tick for the rebind window; 0 when no level is loaded. */
    private static long clientTick() {
        var player = Minecraft.getInstance().player;
        if (player == null || player.level() == null) return 0;
        return player.level().getGameTime();
    }
}
