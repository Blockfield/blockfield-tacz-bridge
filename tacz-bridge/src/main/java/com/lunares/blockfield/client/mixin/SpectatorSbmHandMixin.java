package com.lunares.blockfield.client.mixin;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Points SimpleBedrockModel's first-person animation tracker at the watched teammate's weapon while
 * spectating so TaCZ guns, knives, and grenades initialize and render in first person.
 */
@Pseudo
@Mixin(
        targets =
                "com.github.mcmodderanchor.simplebedrockmodel.v1.client.handler.FirstPersonRenderHandler",
        remap = false)
public abstract class SpectatorSbmHandMixin {
    @Redirect(
            method = "onClientTick",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/player/LocalPlayer;getMainHandItem()Lnet/minecraft/world/item/ItemStack;",
                            remap = true),
            require = 0)
    private static ItemStack blockfield$spectatorSbmMainHand(LocalPlayer player) {
        return BlockfieldClientBridges.host().spectatorHeldMainHand(player);
    }

    @Redirect(
            method = "onClientTick",
            at =
                    @At(
                            value = "FIELD",
                            target = "Lnet/minecraft/world/entity/player/Inventory;selected:I",
                            opcode = Opcodes.GETFIELD,
                            remap = true),
            require = 0)
    private static int blockfield$spectatorSbmSlot(Inventory inventory) {
        if (inventory.player instanceof LocalPlayer local) {
            return BlockfieldClientBridges.host().spectatorSelectedSlotKey(local);
        }
        return inventory.selected;
    }
}
