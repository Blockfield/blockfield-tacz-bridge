// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import com.lunares.blockfield.common.combat.CombatView;
import com.lunares.blockfield.common.combat.KnifeDrawGate;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Reverse callbacks from {@code blockfield_tacz_bridge} into the ARR {@code blockfield} client mod.
 * Registered by {@code BlockFieldClient.onInitializeClient()}.
 */
@Environment(EnvType.CLIENT)
public interface ClientBridgeHost {
    record ShotFrame(Vec3 eye, CombatView.Aim aim, boolean onGround, long capturedAtNs) {}

    @FunctionalInterface
    interface CloseableScope extends AutoCloseable {
        @Override
        void close();
    }

    enum RemoteThirdPerson {
        NONE,
        DRIVEN,
        FALLBACK
    }

    // --- CameraOverhaul aim offset ---
    default void setCameraOverhaulAim(float yaw, float pitch) {}

    // --- Exhausted reload animation flags ---
    default void setSlowOwnGunReload(boolean slow) {}

    default boolean isSlowOwnGunReload() {
        return false;
    }

    default void setSlowReloadPose(boolean slow) {}

    // --- Sprint / ParCool exhaustion ---
    default boolean keepExhaustionMarker(
            Object owner, Object currentPlayer, BooleanSupplier stillExhausted) {
        return false;
    }

    // --- Animation policy ---
    default boolean isAnimationPolicyForcing() {
        return false;
    }

    default Boolean forcedParCoolBoolean(String optionName) {
        return null;
    }

    default boolean isParCoolOptionLocked(String optionName) {
        return false;
    }

    default boolean isSmootherCrawlLocked() {
        return false;
    }

    // --- Uniform / tactical / copycat / HUD suppression ---
    default boolean isUniformEquipped(Player player) {
        return false;
    }

    default boolean isHoldingTacticalItem(Minecraft mc) {
        return false;
    }

    default boolean isInvisibleCopycat(ClientLevel level, BlockPos pos) {
        return false;
    }

    default boolean shouldSuppressNativeHitMarkers() {
        return false;
    }

    default boolean startEquipmentInspect(LocalPlayer player) {
        return false;
    }

    // --- Vest ammo stacks (accessories) ---
    default List<ItemStack> vestStoredStacks(Player player) {
        return List.of();
    }

    // --- Combat input buffer & attack gating ---
    default boolean attacksBlocked(LocalPlayer player) {
        return false;
    }

    default void pollTaczInputBuffer(Minecraft mc, boolean held, long nowNs, Runnable nativePoll) {
        nativePoll.run();
    }

    default boolean isTaczInputBufferPolling() {
        return false;
    }

    default boolean shouldReplayTaczInputBuffer() {
        return false;
    }

    default void observeTaczShootBusy(boolean busy) {}

    default void clearTaczInputBuffer() {}

    // --- Fire frame & combat view sync ---
    default ShotFrame captureFireFrame(LocalPlayer player, Vec3 eye, long nowNs) {
        return new ShotFrame(eye, new CombatView.Aim(0f, 0f), false, nowNs);
    }

    default void sendShotView(
            ClientPacketListener connection,
            ShotFrame captured,
            int round,
            LocalPlayer player,
            long nowNs,
            Runnable sendShotPacket) {
        sendShotPacket.run();
    }

    default boolean isPreMatchNoAttacks() {
        return false;
    }

    default boolean updateLrThrownGrenadeHider(boolean usingItem, long nowMs) {
        return false;
    }

    default void ensureHasSentCarriedItem(Minecraft mc) {}

    // --- Knife draw ready (LR Tactical mixin) ---
    default void syncKnifeDrawLife(LocalPlayer player, boolean alive) {}

    default void onNotHoldingKnife() {}

    default int activeKnifeDrawSeq() {
        return 0;
    }

    default long knifeResendAfterTicks() {
        return 10L;
    }

    default void onSwitchToKnife(long nowTick, long resendAfterTick) {}

    default void maybeRequestKnifeReady(KnifeDrawGate.Tracker gate, long nowTick) {}

    default boolean shouldBlockKnifeSwing(KnifeDrawGate.Tracker gate, long nowTick) {
        return false;
    }

    default CloseableScope drivenPresentationScope(AbstractClientPlayer player) {
        return () -> {};
    }

    // --- Thrown grenade hiding (LR Tactical mixin) ---
    default boolean shouldHideThrownGrenade(LivingEntity entity, ItemStack stack) {
        return false;
    }

    // --- Tablet & medkit & drone link ---
    default boolean isTabletOpen() {
        return false;
    }

    default boolean isTabletShown() {
        return false;
    }

    default boolean isTabletFreshDeploy(long nowNs) {
        return false;
    }

    default void tabletScreenPowerOn(long atNs) {}

    default void tabletScreenPowerOff(long atNs) {}

    default void tabletScreenSettle(long nowNs) {}

    default void tabletScreenUpdate() {}

    default boolean isTabletScreenAvailable() {
        return false;
    }

    default ResourceLocation tabletScreenTexture() {
        return null;
    }

    default int tabletScreenWidth() {
        return 0;
    }

    default int tabletScreenHeight() {
        return 0;
    }

    default Matrix4f tabletGlassPose(Matrix4fc bone, float width, float height, float z) {
        return new Matrix4f(bone);
    }

    default void setTabletGlassClip(Matrix4fc clip, int guiWidth, int guiHeight) {}

    default void clearTabletGlassClip() {}

    default boolean isMedkitChanneling() {
        return false;
    }

    default void registerDroneLinkTransition() {}

    default boolean takeDroneLinkEnded() {
        return false;
    }

    default boolean takeDroneLinkStarted() {
        return false;
    }

    // --- Remote PlayerAnimator presentation ---
    default boolean isRemotePaDriven(Entity entity) {
        return false;
    }

    default Boolean remotePaFixedHand(Entity entity) {
        return null;
    }

    default RemoteThirdPerson remotePaThirdPerson(Entity entity) {
        return RemoteThirdPerson.NONE;
    }

    default float remotePaAim(Entity entity) {
        return 0f;
    }

    default String remotePaFallback(Entity entity) {
        return null;
    }

    // --- Tracers & sound pipeline ---
    default boolean serverTracersReplaceNative() {
        return false;
    }

    default Vec3 serverTracerMuzzle(Minecraft mc, Camera camera) {
        return camera.getPosition();
    }

    default float[] serverTracerColors(
            float[] override,
            ResourceLocation displayId,
            ResourceLocation gunId,
            ResourceLocation ammoId) {
        return override != null ? override : new float[] {1f, 1f, 1f};
    }

    default boolean shouldDrawFirstPersonTracer(double length, double forwardDot, int tickCount) {
        return false;
    }

    default Vec3 firstPersonTracerFront(Vec3 muzzle, Vec3 bulletPos) {
        return bulletPos;
    }

    default float firstPersonTracerAlpha(double dist) {
        return 0f;
    }

    default float firstPersonTracerAlphaNear() {
        return 0f;
    }

    default float firstPersonTracerHalfWidth(float tracerSizeOverride, double dist) {
        return 0f;
    }

    default Vec3 soundCameraPosition(Minecraft mc) {
        return Vec3.ZERO;
    }

    default boolean isSoundPipelineEnabled() {
        return false;
    }

    default float soundInverseDistanceGain(float dist, float soundDistance) {
        return 1f;
    }

    default AbstractClientPlayer spectatorWatchedPlayer(Minecraft mc) {
        return null;
    }

    default AbstractClientPlayer spectatorEffectivePlayer(Minecraft mc) {
        return mc != null ? mc.player : null;
    }

    default ItemStack spectatorHeldMainHand(LocalPlayer local) {
        return local.getMainHandItem();
    }

    default int spectatorSelectedSlotKey(LocalPlayer local) {
        return local.getInventory().selected;
    }

    default void spectatorRenderPlayerArm(
            PlayerRenderer renderer,
            PoseStack pose,
            MultiBufferSource buffers,
            int light,
            AbstractClientPlayer target,
            boolean right) {}

    ClientBridgeHost NOOP = new ClientBridgeHost() {};
}
