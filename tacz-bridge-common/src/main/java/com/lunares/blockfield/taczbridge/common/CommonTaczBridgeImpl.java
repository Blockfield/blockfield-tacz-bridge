// SPDX-License-Identifier: GPL-3.0-only
package com.lunares.blockfield.taczbridge.common;

import com.lunares.blockfield.common.bridge.CommonTaczBridge;
import com.lunares.blockfield.common.combat.KnifeDrawGate;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Common-side TaCZ bridge implementation discovered via {@link java.util.ServiceLoader}. */
public final class CommonTaczBridgeImpl implements CommonTaczBridge {
    @Override
    public int putAwayTicks(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) return 0;
        ResourceLocation id = gun.getGunId(stack);
        if (id == null) return 0;
        Optional<Double> seconds =
                TimelessAPI.getCommonGunIndex(id)
                        .map(idx -> (double) idx.getGunData().getPutAwayTime());
        if (seconds.isEmpty()) {
            seconds =
                    TimelessAPI.getClientGunIndex(id)
                            .map(idx -> (double) idx.getGunData().getPutAwayTime());
        }
        return seconds.map(s -> KnifeDrawGate.msToTicks(Math.round(s * 1000.0))).orElse(0);
    }

    @Override
    public ResourceLocation gunIdOrNull(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        IGun gun = IGun.getIGunOrNull(stack);
        return gun == null ? null : gun.getGunId(stack);
    }
}
