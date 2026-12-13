package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.tacz.guns.network.message.ServerMessageSyncBaseTimestamp;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Anchors {@link TaczWeaponReady}'s monotonic wire timestamp clock whenever TaCZ syncs its base
 * timestamp, so OS wall-clock steps never shift outgoing shot timestamps.
 */
@Mixin(value = ServerMessageSyncBaseTimestamp.class, remap = false)
public abstract class ClientSyncBaseTimestampMixin {
    @Inject(method = "handle", at = @At("HEAD"), remap = false)
    private static void blockfield$anchorMonotonicBase(
            ServerMessageSyncBaseTimestamp message,
            ClientPlayNetworking.Context context,
            CallbackInfo ci) {
        TaczWeaponReady.onSyncBaseTimestamp(System.nanoTime());
    }
}
