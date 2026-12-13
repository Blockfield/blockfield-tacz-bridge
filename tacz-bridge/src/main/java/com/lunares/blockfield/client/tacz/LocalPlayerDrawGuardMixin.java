package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.FirstShotDrawGuard;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.resource.index.ClientGunIndex;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Arms {@link FirstShotDrawGuard} after every local draw to a gun (see its javadoc). */
@Mixin(targets = "com.tacz.guns.client.gameplay.LocalPlayerDraw", remap = false)
public abstract class LocalPlayerDrawGuardMixin {
    @Shadow @Final private LocalPlayerDataHolder data;

    @Inject(method = "draw", at = @At("RETURN"), remap = false)
    private void blockfield$armFirstShotGuard(CallbackInfo ci) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        var mainHand = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(mainHand);
        if (gun == null) {
            TaczWeaponReady.onNotHoldingGun();
            return;
        }
        long drawMs =
                TimelessAPI.getClientGunIndex(gun.getGunId(mainHand))
                        .map(ClientGunIndex::getGunData)
                        .map(gunData -> (long) (gunData.getDrawTime() * 1000))
                        .orElse(700L);
        long putAwayMs =
                Math.max(
                        0L,
                        Math.min(5_000L, data.clientDrawTimestamp - System.currentTimeMillis()));
        long totalDrawMs = putAwayMs + drawMs;
        long nowNs = System.nanoTime();
        String weaponKey = gun.getGunId(mainHand) + "@" + player.getInventory().selected;
        // Gun id + slot: only a different gun drops a tap queued for the previous one.
        FirstShotDrawGuard.onDrawToGun(nowNs, totalDrawMs, weaponKey, player.level().getGameTime());
        TaczWeaponReady.onDrawToGun(weaponKey, totalDrawMs, nowNs);
    }
}
