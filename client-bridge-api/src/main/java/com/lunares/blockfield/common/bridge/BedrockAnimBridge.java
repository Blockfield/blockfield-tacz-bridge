// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/**
 * Client-side Bedrock/Lua first-person equipment animation bridge SPI (tablet, medkit, M18 smoke,
 * held-equipment sway). Implemented by {@code blockfield_tacz_bridge}.
 */
@Environment(EnvType.CLIENT)
public interface BedrockAnimBridge {
    default void registerAll() {}

    default void onM18SmokeNativeRelease(LivingEntity entity, boolean cancelled) {}

    default void advanceMedkit(long nowNs) {}

    default boolean renderMedkitHands(
            LocalPlayer player,
            PoseStack pose,
            MultiBufferSource.BufferSource buffers,
            int light,
            float partialTick) {
        return false;
    }

    default long openTablet(LocalPlayer player) {
        return 0L;
    }

    default void refreshTabletScreen() {}

    default boolean tabletHasGlass() {
        return false;
    }

    default boolean tabletAnimates(ItemStack stack) {
        return false;
    }

    default boolean renderTabletHands(
            LocalPlayer player,
            PoseStack pose,
            MultiBufferSource.BufferSource buffers,
            int light,
            float partialTick) {
        return false;
    }

    default void applyHeldEquipmentMovement(
            PoseStack pose, AbstractClientPlayer player, float partialTick, int side) {}

    BedrockAnimBridge NOOP = new BedrockAnimBridge() {};
}
