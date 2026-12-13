package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.client.event.FirstPersonRenderEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Ensures TaCZ's fallback hand-render gate compares against the watched teammate's main hand. */
@Mixin(value = FirstPersonRenderEvent.class, remap = false)
public abstract class SpectatorTaczHandEventMixin {
    @Redirect(
            method = "onRenderHand",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/player/LocalPlayer;getMainHandItem()Lnet/minecraft/world/item/ItemStack;",
                            remap = true),
            remap = false,
            require = 0)
    private static ItemStack blockfield$spectatorHandCheck(LocalPlayer player) {
        return BlockfieldClientBridges.host().spectatorHeldMainHand(player);
    }
}
