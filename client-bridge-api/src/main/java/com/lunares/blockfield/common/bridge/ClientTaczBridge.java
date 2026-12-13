// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import com.lunares.blockfield.common.combat.AnimationResources;
import com.lunares.blockfield.common.combat.LrAssets;
import com.lunares.blockfield.common.combat.TaczAssets;
import com.lunares.blockfield.network.packet.DistantShotS2CPacket;
import com.lunares.blockfield.network.packet.WeaponReadyS2CPacket;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Client-side TaCZ / CameraOverhaul / TaCZ-Tweaks bridge SPI. Implemented by the GPL-3.0 {@code
 * blockfield_tacz_bridge} mod and discovered via {@link java.util.ServiceLoader}.
 */
@Environment(EnvType.CLIENT)
public interface ClientTaczBridge {
    record ShotDebugState(boolean aimKeyDown, float clientAim, float syncedAim) {}

    record GunHudSnapshot(
            boolean inventoryAmmo,
            int reserve,
            int chamber,
            int loaded,
            int magazine,
            float reloadProgress,
            boolean reloading,
            boolean infinite,
            boolean overheatLocked,
            String fireModeKey,
            String ammoId) {}

    record GunSilhouetteResult(Kind kind, Consumer<PoseStack> drawer) {
        public enum Kind {
            NOT_GUN,
            MODEL_UNAVAILABLE,
            READY
        }

        public static final GunSilhouetteResult NOT_GUN =
                new GunSilhouetteResult(Kind.NOT_GUN, null);
        public static final GunSilhouetteResult MODEL_UNAVAILABLE =
                new GunSilhouetteResult(Kind.MODEL_UNAVAILABLE, null);

        public static GunSilhouetteResult ready(Consumer<PoseStack> drawer) {
            return new GunSilhouetteResult(Kind.READY, drawer);
        }
    }

    @FunctionalInterface
    interface GunHitCallback {
        void onHit(Entity victim, Entity attacker, boolean headShot, float baseAmount);
    }

    @FunctionalInterface
    interface GunKillCallback {
        void onKill(Entity victim, Entity attacker, boolean headShot);
    }

    record ForgeSettingSpec(
            String modId,
            String className,
            String field,
            String label,
            double min,
            double max,
            double step,
            boolean replaced) {}

    default void initGunBalance() {}

    default void playDistantShot(DistantShotS2CPacket packet) {}

    default void onWeaponReady(LocalPlayer player, WeaponReadyS2CPacket packet, long nowNs) {}

    default void resetWeaponReady() {}

    default void syncWeaponReadyLife(LocalPlayer player, boolean alive) {}

    default void onGuardPlayerReset() {}

    default void onGuardScreenChanged() {}

    default void resetFirstShotDrawGuard() {}

    default void onClientTick(Minecraft mc, long nowNs) {}

    default void reapplyPredictedFireMode(LocalPlayer player, long nowNs) {}

    default boolean isGun(ItemStack stack) {
        return false;
    }

    default boolean isMainHandGun(LocalPlayer player) {
        return false;
    }

    default ResourceLocation gunId(ItemStack stack) {
        return null;
    }

    default ResourceLocation killfeedGunId(ItemStack stack) {
        return null;
    }

    default ItemStack matchHandGunForKillfeed(
            ItemStack hand, ResourceLocation weapon, ResourceLocation modernKineticGun) {
        return null;
    }

    default ItemStack syntheticGunStackForKillfeed(
            ResourceLocation weapon, ResourceLocation modernKineticGun) {
        return null;
    }

    default boolean isAiming(LocalPlayer player) {
        return false;
    }

    default ShotDebugState shotDebugState(LocalPlayer player) {
        return new ShotDebugState(false, 0f, 0f);
    }

    default long extractShootTimestamp(Object payload) {
        return -1L;
    }

    default KeyMapping shootKey() {
        return null;
    }

    default KeyMapping interactKey() {
        return null;
    }

    default void registerGunHitCallbacks(GunHitCallback onHurt, GunKillCallback onKill) {}

    default void playRelativeGunSound(ResourceLocation id, float volume, float pitch) {}

    default Vec3 muzzleRenderOffset() {
        return null;
    }

    default float[] tracerColor(
            ResourceLocation displayId, ResourceLocation gunId, ResourceLocation ammoId) {
        return null;
    }

    default boolean isFirstPersonTracerEnabled() {
        return true;
    }

    default ResourceLocation defaultBulletTexture() {
        return ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    }

    default String gunSilhouetteKey(ItemStack stack) {
        return null;
    }

    default GunSilhouetteResult gunSilhouetteDrawer(ItemStack stack) {
        return GunSilhouetteResult.NOT_GUN;
    }

    default void markGuiRenderTimestamp() {}

    default GunHudSnapshot gunHudSnapshot(ItemStack held, Player player) {
        return null;
    }

    default Map<ResourceLocation, Object> taczGunDisplays() {
        return Map.of();
    }

    default AnimationResources.Digest retainTaczDisplay(TaczAssets assets, String id, Object pojo) {
        return null;
    }

    default AnimationResources.Digest retainLrDisplay(LrAssets assets, String id, Object display) {
        return null;
    }

    default boolean isKnownNativeCapsule(String id) {
        return false;
    }

    default boolean dispatchNativeCapsule(String id, RegistryFriendlyByteBuf buf) {
        return false;
    }

    default List<ForgeSettingSpec> taczForgeSettings() {
        return List.of();
    }

    default Object taczEmptyCrosshairValue() {
        return null;
    }

    record SpectatorGunAmmo(int loaded, int magazine, int reserve, boolean reloading) {}

    default void registerSpectatorHooks() {}

    default void tickSpectator(Minecraft mc) {}

    default int spectatorGunKey(ItemStack stack) {
        return 0;
    }

    default boolean isSpectatorTargetAiming(AbstractClientPlayer target) {
        return false;
    }

    default float spectatorTargetAimProgress(AbstractClientPlayer target) {
        return 0f;
    }

    default SpectatorGunAmmo readSpectatorGunAmmo(
            AbstractClientPlayer target, int reserveFromServer) {
        return null;
    }

    default String cameraOverhaulConfigClassName() {
        return null;
    }

    ClientTaczBridge NOOP = new ClientTaczBridge() {};
}
