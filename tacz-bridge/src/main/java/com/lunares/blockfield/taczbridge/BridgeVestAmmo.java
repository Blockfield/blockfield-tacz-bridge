package com.lunares.blockfield.taczbridge;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** Counts TaCZ ammo and ammo boxes stored inside the player's Blockfield chest rig. */
public final class BridgeVestAmmo {
    private BridgeVestAmmo() {}

    public static boolean hasAmmoFor(Player player, ItemStack gun) {
        return countAmmoFor(player, gun) != 0;
    }

    public static int countAmmoFor(Player player, ItemStack gun) {
        int total = 0;
        for (ItemStack stored : BlockfieldClientBridges.host().vestStoredStacks(player)) {
            if (stored.getItem() instanceof IAmmo ammo && ammo.isAmmoOfGun(gun, stored)) {
                total += stored.getCount();
            } else if (stored.getItem() instanceof IAmmoBox box
                    && box.isAmmoBoxOfGun(gun, stored)) {
                if (box.isAllTypeCreative(stored) || box.isCreative(stored)) return -1;
                total += box.getAmmoCount(stored);
            }
        }
        return total;
    }
}
