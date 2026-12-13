// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import com.lunares.blockfield.common.combat.AnimationPolicy;
import com.lunares.blockfield.common.combat.ObserverReducer;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * Client-side ParCool bridge SPI. Implemented by the GPL-3.0 {@code blockfield_tacz_bridge} mod and
 * discovered via {@link java.util.ServiceLoader}.
 */
@Environment(EnvType.CLIENT)
public interface ClientParCoolBridge {
    record StaminaSnapshot(int value, int max, boolean exhausted) {
        public static final StaminaSnapshot EMPTY = new StaminaSnapshot(0, 0, false);
    }

    default void resetStaminaForNewLife(LocalPlayer player) {}

    default void cancelCrawl(LocalPlayer player) {}

    default void consumeStamina(LocalPlayer player, int amount) {}

    default StaminaSnapshot stamina(Player player) {
        return StaminaSnapshot.EMPTY;
    }

    default void registerHudHider(Runnable onRender, BooleanSupplier shouldCancel) {}

    default void forceFastRunAuto() {}

    default int leanIntentMask() {
        return 0;
    }

    /**
     * Decodes and dispatches a ParCool {@code ActionStateBroadcastPayload} carried in a capsule.
     *
     * @return {@code false} if decoding failed (wire defect); {@code true} otherwise.
     */
    default boolean dispatchActionStateBroadcast(byte[] bytes) {
        return true;
    }

    default void installRemotePresentation(
            AbstractClientPlayer player,
            ObserverReducer.Result reduced,
            AnimationPolicy policy,
            float fractionA,
            float fractionR) {}

    default boolean isRemoteDriven(AbstractClientPlayer player) {
        return false;
    }

    default void clearRemotePresentation(AbstractClientPlayer player) {}

    default void clearAllRemotePresentations() {}

    default void runInRemotePresentationScope(AbstractClientPlayer target, Runnable action) {
        action.run();
    }

    ClientParCoolBridge NOOP = new ClientParCoolBridge() {};
}
