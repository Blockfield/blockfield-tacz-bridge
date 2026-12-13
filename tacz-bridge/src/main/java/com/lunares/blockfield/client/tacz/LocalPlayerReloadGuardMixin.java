package com.lunares.blockfield.client.tacz;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lunares.blockfield.client.combat.FirstPersonDrawReady;
import com.lunares.blockfield.client.combat.FirstShotDrawGuard;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.common.combat.TaczWeaponReadyGate;
import com.tacz.guns.api.DefaultAssets;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.api.item.gun.AbstractGunItem;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.gameplay.LocalPlayerReload;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import com.tacz.guns.util.AttachmentDataUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client-side TaCZ reload readiness (protocol 16+, {@code backlog:blockfield#205} stage 2):
 *
 * <ul>
 *   <li>Pressing {@code R} during draw or bolting queues one reload and fires it as soon as local
 *       draw/bolt ends instead of being swallowed by {@code clientStateLock} ({@code #202}) or
 *       leaking a ghost reload after TaCZ's 250 ms lock timeout at RTT &gt;= 250 ms.
 *   <li>Priority 1500 wraps outside {@code tacz-tweaks}'s {@code reload_interrupts_shooting}
 *       handler (priority 1000) so stale server-synced draw/reload flags neither block reloads
 *       across stalls nor permit ghost double-reloads.
 *   <li>Records local reload duration on {@code doReload} and routes {@code cancelReload} through
 *       local reload state so shell-by-shell cancels work before S2C sync and sprint unlocks
 *       immediately when local reload ends across stalls.
 * </ul>
 */
@Mixin(value = LocalPlayerReload.class, priority = 1500, remap = false)
public abstract class LocalPlayerReloadGuardMixin {
    @Shadow @Final private LocalPlayer player;

    @Inject(method = "reload", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$queueOrDeduplicateReload(CallbackInfo ci) {
        if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("parcool")
                && com.lunares.blockfield.common.combat.ParCoolCombatRestrictions.isHandsBusy(
                        player)) {
            ci.cancel();
            return;
        }
        long nowNs = System.nanoTime();
        TaczWeaponReady.observeHeldGun(player, nowNs);
        if (!TaczWeaponReady.serverSupportsReady()) return;
        if (TaczWeaponReady.isLocalReloading(nowNs)) {
            ci.cancel();
            return;
        }
        if (TaczWeaponReady.shouldQueueReload(
                nowNs, FirstPersonDrawReady.isAwaitingVisualDraw(player))) {
            ItemStack hand = player.getMainHandItem();
            if (hand.getItem() instanceof AbstractGunItem gun && !gun.useInventoryAmmo(hand)) {
                IGunOperator op = IGunOperator.fromLivingEntity(player);
                if (!op.needCheckAmmo() || gun.canReload(player, hand)) {
                    TaczWeaponReady.queuePendingReload(nowNs);
                    FirstShotDrawGuard.dropQueuedTap();
                }
            }
            ci.cancel();
        }
    }

    @WrapOperation(
            method = "lambda$reload$2",
            at =
                    @At(
                            value = "FIELD",
                            target =
                                    "Lcom/tacz/guns/client/gameplay/LocalPlayerDataHolder;clientStateLock:Z",
                            opcode = Opcodes.GETFIELD),
            remap = false)
    private boolean blockfield$overrideReloadStateLock(
            LocalPlayerDataHolder instance, Operation<Boolean> original) {
        if (!TaczWeaponReady.serverSupportsReady()) {
            return original.call(instance);
        }
        boolean deferReload =
                IGunOperator.fromLivingEntity(player).getSynMeleeCoolDown() > 0L
                        || FirstPersonDrawReady.isAwaitingVisualDraw(player);
        return TaczWeaponReady.isReloadBlockedByStateLock(System.nanoTime(), deferReload);
    }

    @Inject(method = "doReload", at = @At("HEAD"), remap = false)
    private void blockfield$onReloadStarted(
            IGun gun,
            GunDisplayInstance display,
            GunData gunData,
            ItemStack mainHandItem,
            CallbackInfo ci) {
        if (!TaczWeaponReady.serverSupportsReady()) return;
        boolean openBolt = gunData.getBolt() == Bolt.OPEN_BOLT;
        boolean rawManualBolt = gunData.getBolt() == Bolt.MANUAL_ACTION;
        boolean burstFireMode = gun.getFireMode(mainHandItem) == FireMode.BURST;
        boolean manualBolt =
                TaczWeaponReadyGate.isManualBoltActive(
                        rawManualBolt, burstFireMode, gunData.getScript() != null);
        int stackMag = gun.getCurrentAmmoCount(mainHandItem);
        int curMag = TaczWeaponReady.predictedMagAmmo(manualBolt, stackMag);
        boolean emptyChamber =
                !gun.hasBulletInBarrel(mainHandItem) || TaczWeaponReady.hasPredictedEmptyChamber();
        boolean empty =
                openBolt
                        ? curMag <= 0
                        : (rawManualBolt ? emptyChamber : (curMag <= 0 && emptyChamber));
        // Mirror predicted post-shot ammo/chamber onto the client stack before TaCZ plays reload
        // sounds and triggers the Lua state machine so fast R presses at RTT > 100 ms pick the
        // matching empty/tactical animation and shell loop count.
        if (curMag < stackMag) {
            gun.setCurrentAmmoCount(mainHandItem, curMag);
        }
        if (!openBolt && empty && gun.hasBulletInBarrel(mainHandItem)) {
            gun.setBulletInBarrel(mainHandItem, false);
        }
        var stateMachine = display != null ? display.getAnimationStateMachine() : null;
        if (stateMachine != null) {
            stateMachine.processContextIfExist(ctx -> ctx.setCurrentGunItem(mainHandItem));
        }
        int maxAmmo = AttachmentDataUtils.getAmmoCountWithAttachment(mainHandItem, gunData);
        int missing = Math.max(1, maxAmmo - curMag);
        int magExtendLevel = AttachmentDataUtils.getMagExtendLevel(mainHandItem, gunData);
        var cd = gunData.getReloadData() != null ? gunData.getReloadData().getCooldown() : null;
        double emptySec = cd != null ? cd.getEmptyTime() : 0.0;
        double tacSec = cd != null ? cd.getTacticalTime() : 0.0;
        boolean hasScope =
                !DefaultAssets.isEmptyAttachmentId(
                        gun.getAttachmentId(mainHandItem, AttachmentType.SCOPE));
        TaczWeaponReadyGate.ReloadSpec spec =
                TaczWeaponReadyGate.estimateReloadSpec(
                        empty,
                        missing,
                        magExtendLevel,
                        emptySec,
                        tacSec,
                        gunData.getScriptParam(),
                        hasScope,
                        burstFireMode);
        TaczWeaponReady.onReloadStarted(
                System.nanoTime(), spec.durationMs(), spec.interruptible(), spec.endingMs());
        FirstShotDrawGuard.dropQueuedTap();
    }

    @WrapOperation(
            method = "lambda$cancelReload$0",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/tacz/guns/api/entity/IGunOperator;getSynReloadState()Lcom/tacz/guns/api/entity/ReloadState;"),
            remap = false)
    private ReloadState blockfield$cancelReloadState(
            IGunOperator op, Operation<ReloadState> original) {
        return TaczWeaponReady.localReloadStateOrFallback(System.nanoTime(), original.call(op));
    }

    @Inject(
            method = "cancelReload(Lcom/tacz/guns/client/resource/GunDisplayInstance;)V",
            at = @At("HEAD"),
            remap = false)
    private void blockfield$onCancelReload(GunDisplayInstance display, CallbackInfo ci) {
        if (TaczWeaponReady.serverSupportsReady()) {
            TaczWeaponReady.onLocalReloadCancelled(System.nanoTime());
        }
    }
}
