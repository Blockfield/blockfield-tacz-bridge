package com.lunares.blockfield.taczbridge;

import com.lunares.blockfield.client.grenade.M18SmokeAnimations;
import com.lunares.blockfield.client.render.EquipmentAnimations;
import com.lunares.blockfield.client.render.HeldEquipmentMovement;
import com.lunares.blockfield.client.render.MedkitAnimations;
import com.lunares.blockfield.client.render.TabletAnimations;
import com.lunares.blockfield.common.bridge.BedrockAnimBridge;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

@Environment(EnvType.CLIENT)
public final class BedrockAnimBridgeImpl implements BedrockAnimBridge {
    @Override
    public void registerAll() {
        M18SmokeAnimations.register();
        EquipmentAnimations.register();
        TabletAnimations.register();
    }

    @Override
    public void onM18SmokeNativeRelease(LivingEntity entity, boolean cancelled) {
        M18SmokeAnimations.onNativeRelease(entity, cancelled);
    }

    @Override
    public void advanceMedkit(long nowNs) {
        MedkitAnimations.advance(nowNs);
    }

    @Override
    public boolean renderMedkitHands(
            LocalPlayer player,
            PoseStack pose,
            MultiBufferSource.BufferSource buffers,
            int light,
            float partialTick) {
        return MedkitAnimations.renderHands(player, pose, buffers, light, partialTick);
    }

    @Override
    public long openTablet(LocalPlayer player) {
        return TabletAnimations.open(player);
    }

    @Override
    public void refreshTabletScreen() {
        TabletAnimations.refreshScreen();
    }

    @Override
    public boolean tabletHasGlass() {
        return TabletAnimations.hasGlass();
    }

    @Override
    public boolean tabletAnimates(ItemStack stack) {
        return TabletAnimations.animates(stack);
    }

    @Override
    public boolean renderTabletHands(
            LocalPlayer player,
            PoseStack pose,
            MultiBufferSource.BufferSource buffers,
            int light,
            float partialTick) {
        return TabletAnimations.renderHands(player, pose, buffers, light, partialTick);
    }

    @Override
    public void applyHeldEquipmentMovement(
            PoseStack pose, AbstractClientPlayer player, float partialTick, int side) {
        HeldEquipmentMovement.apply(pose, player, partialTick, side);
    }
}
