package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.event.common.GunFireEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.event.FirstPersonRenderGunEvent;
import com.tacz.guns.client.model.functional.MuzzleFlashRender;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Triggers first-person gun recoil sway and muzzle flash when the watched teammate fires. */
@Mixin(value = FirstPersonRenderGunEvent.class, remap = false)
public abstract class SpectatorTaczFireMixin {
    @Shadow(remap = false)
    private static long shootTimeStamp;

    @Inject(method = "onGunFire", at = @At("HEAD"), remap = false)
    private static void blockfield$spectatorGunFire(GunFireEvent event, CallbackInfo ci) {
        if (!event.getLogicalSide().isClient()) return;
        Minecraft mc = Minecraft.getInstance();
        AbstractClientPlayer target = BlockfieldClientBridges.host().spectatorWatchedPlayer(mc);
        if (target == null) return;
        LivingEntity shooter = event.getShooter();
        if (!target.equals(shooter)) return;
        ItemStack mainHand = target.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(mainHand);
        if (gun == null) return;
        TimelessAPI.getClientGunIndex(gun.getGunId(mainHand))
                .ifPresent(
                        ignored -> {
                            shootTimeStamp = System.currentTimeMillis();
                            MuzzleFlashRender.onShoot();
                        });
    }
}
