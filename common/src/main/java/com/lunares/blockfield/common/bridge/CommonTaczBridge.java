// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Common-side SPI implemented by the GPL TaCZ bridge module. */
public interface CommonTaczBridge {
    /** Put-away duration in ceiling ticks for a TaCZ firearm, or 0 when not a gun / unavailable. */
    int putAwayTicks(ItemStack stack);

    /** Firearm id when {@code stack} is a TaCZ gun, or {@code null} otherwise. */
    ResourceLocation gunIdOrNull(ItemStack stack);

    /** True when {@code stack} is a TaCZ firearm. */
    default boolean isGun(ItemStack stack) {
        return gunIdOrNull(stack) != null;
    }

    CommonTaczBridge NOOP =
            new CommonTaczBridge() {
                @Override
                public int putAwayTicks(ItemStack stack) {
                    return 0;
                }

                @Override
                public ResourceLocation gunIdOrNull(ItemStack stack) {
                    return null;
                }
            };
}
