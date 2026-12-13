package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.common.combat.TaczWeaponReadyGate;
import com.lunares.blockfield.taczbridge.BridgeVestAmmo;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.api.item.gun.AbstractGunItem;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.util.AttachmentDataUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Клиентский гейт перезарядки TACZ (LocalPlayerReload.reload) смотрит только в инвентарь и на
 * серверно-синхронизированный ItemStack. Разрешаем запрос перезарядки, если боеприпас есть в
 * разгрузочном жилете или инвентаре и магазин (с учётом отправленных выстрелов во время сталла)
 * неполон.
 */
@Mixin(AbstractGunItem.class)
public abstract class AbstractGunItemMixin {

    @Inject(method = "canReload", at = @At("RETURN"), cancellable = true, remap = false)
    private void blockfield$canReloadFromVest(
            LivingEntity shooter, ItemStack gunItem, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue() || !(shooter instanceof LocalPlayer player)) return;
        AbstractGunItem self = (AbstractGunItem) (Object) this;
        if (blockfield$canReloadWithPredictedAmmo(self, player, gunItem)) {
            cir.setReturnValue(true);
        }
    }

    @Unique
    private static boolean blockfield$canReloadWithPredictedAmmo(
            AbstractGunItem self, LocalPlayer player, ItemStack gunItem) {
        if (self.useInventoryAmmo(gunItem)) return false;
        var indexOpt = TimelessAPI.getCommonGunIndex(self.getGunId(gunItem));
        if (indexOpt.isEmpty()) return false;
        var gunData = indexOpt.orElseThrow().getGunData();
        int maxAmmoCount = AttachmentDataUtils.getAmmoCountWithAttachment(gunItem, gunData);
        boolean manualBolt =
                TaczWeaponReadyGate.isManualBoltActive(
                        gunData.getBolt() == Bolt.MANUAL_ACTION,
                        self.getFireMode(gunItem) == FireMode.BURST,
                        gunData.getScript() != null);
        int currentAmmoCount =
                TaczWeaponReady.predictedMagAmmo(manualBolt, self.getCurrentAmmoCount(gunItem));
        if (currentAmmoCount >= maxAmmoCount) return false;
        if (gunData.getReloadData() != null && gunData.getReloadData().isInfinite()) return true;
        if (self.useDummyAmmo(gunItem)) {
            return self.getDummyAmmoAmount(gunItem) > 0;
        }
        return BridgeVestAmmo.hasAmmoFor(player, gunItem)
                || blockfield$hasVanillaInventoryAmmo(player, gunItem);
    }

    @Unique
    private static boolean blockfield$hasVanillaInventoryAmmo(
            LocalPlayer player, ItemStack gunItem) {
        Inventory inventory = player.getInventory();
        if (inventory == null || inventory.items == null) return false;
        for (int i = 0; i < inventory.items.size(); i++) {
            ItemStack stack = inventory.items.get(i);
            if (stack == null || stack.isEmpty()) continue;
            if (stack.getItem() instanceof IAmmo ammo && ammo.isAmmoOfGun(gunItem, stack)) {
                return true;
            }
            if (stack.getItem() instanceof IAmmoBox box
                    && box.isAmmoBoxOfGun(gunItem, stack)
                    && (box.isAllTypeCreative(stack)
                            || box.isCreative(stack)
                            || box.getAmmoCount(stack) > 0)) {
                return true;
            }
        }
        return false;
    }
}
