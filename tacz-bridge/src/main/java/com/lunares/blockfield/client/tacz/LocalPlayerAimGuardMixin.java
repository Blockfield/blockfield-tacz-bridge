package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.combat.ParCoolCombatRestrictions;
import com.lunares.blockfield.taczbridge.SpectatorTaczBridge;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.gameplay.LocalPlayerAim;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.resource.modifier.custom.AdsModifier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Monotonic client ADS progress prediction ({@code backlog:blockfield#205} stage 3): anchors {@code
 * aim(boolean)} on {@code System.nanoTime()} so tick 1 never jumps ahead by a stale idle {@code
 * clientAimingTimestamp} delta and client ADS stays smooth across stalls without waiting on server
 * sync. Also drops/blocks ADS during hands-busy parkour actions and prone stance transitions.
 */
@Mixin(value = LocalPlayerAim.class, remap = false)
public abstract class LocalPlayerAimGuardMixin {
    @Shadow @Final private LocalPlayerDataHolder data;
    @Shadow @Final private LocalPlayer player;

    @Shadow
    public abstract void aim(boolean isAim);

    @Unique
    private boolean blockfield$adsBlocked() {
        return ParCoolCombatRestrictions.isStanceTransitionAdvancing(player)
                || (FabricLoader.getInstance().isModLoaded("parcool")
                        && ParCoolCombatRestrictions.isHandsBusy(player));
    }

    @Inject(method = "aim", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$blockAimStart(boolean isAim, CallbackInfo ci) {
        if (isAim && blockfield$adsBlocked()) {
            data.clientIsAiming = false;
            TaczWeaponReady.onLocalAimChanged(false, System.nanoTime());
            ci.cancel();
        }
    }

    @Inject(method = "aim", at = @At("TAIL"), remap = false)
    private void blockfield$onLocalAim(boolean isAim, CallbackInfo ci) {
        ItemStack mainHand = player.getMainHandItem();
        if (!(mainHand.getItem() instanceof IGun)) return;
        TaczWeaponReady.onLocalAimChanged(data.clientIsAiming, System.nanoTime());
    }

    @Inject(method = "tickAimingProgress", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$tickMonotonicAim(CallbackInfo ci) {
        AbstractClientPlayer watched =
                BlockfieldClientBridges.host().spectatorWatchedPlayer(Minecraft.getInstance());
        if (watched != null) {
            SpectatorTaczBridge.tickSpectatorAim(data, watched);
            ci.cancel();
            return;
        }
        ItemStack mainHand = player.getMainHandItem();
        if (!(mainHand.getItem() instanceof IGun iGun)) {
            data.clientAimingProgress = 0f;
            LocalPlayerDataHolder.oldAimingProgress = 0f;
            TaczWeaponReady.resetLocalAim();
            ci.cancel();
            return;
        }
        if (System.currentTimeMillis() - data.clientDrawTimestamp < 0L) {
            data.clientIsAiming = false;
        }
        if (data.clientIsAiming && blockfield$adsBlocked()) {
            aim(false);
        }
        var indexOpt = TimelessAPI.getCommonGunIndex(iGun.getGunId(mainHand));
        if (indexOpt.isEmpty()) {
            data.clientAimingProgress = 0f;
            LocalPlayerDataHolder.oldAimingProgress = 0f;
            TaczWeaponReady.resetLocalAim();
            ci.cancel();
            return;
        }
        float aimTime = indexOpt.get().getGunData().getAimTime();
        IGunOperator operator = IGunOperator.fromLivingEntity(player);
        if (operator != null && operator.getCacheProperty() != null) {
            Float cached = operator.getCacheProperty().getCache(AdsModifier.ID);
            if (cached != null) {
                aimTime = cached;
            }
        }
        LocalPlayerDataHolder.oldAimingProgress = data.clientAimingProgress;
        data.clientAimingProgress =
                TaczWeaponReady.tickLocalAim(data.clientIsAiming, aimTime, System.nanoTime());
        data.clientAimingTimestamp = System.currentTimeMillis();
        ci.cancel();
    }
}
