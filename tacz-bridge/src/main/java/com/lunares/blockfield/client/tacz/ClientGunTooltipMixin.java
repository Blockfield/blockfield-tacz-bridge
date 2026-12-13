package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.balance.BodyPartMultipliersClient;
import com.tacz.guns.client.tooltip.ClientGunTooltip;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Replaces the native TaCZ headshot tooltip line with synced absolute body-part multipliers. */
@Mixin(ClientGunTooltip.class)
public abstract class ClientGunTooltipMixin {
    @Shadow(remap = false)
    private ItemStack gun;

    @Shadow(remap = false)
    private MutableComponent headShotMultiplier;

    @Shadow(remap = false)
    private int maxWidth;

    @Inject(method = "getText", at = @At("TAIL"), remap = false)
    private void blockfield$replaceHeadshotLine(CallbackInfo ci) {
        if (this.headShotMultiplier == null) return;
        this.headShotMultiplier =
                Component.literal(BodyPartMultipliersClient.formatForItem(this.gun));
        Font font = Minecraft.getInstance().font;
        if (font != null) {
            this.maxWidth = Math.max(font.width(this.headShotMultiplier), this.maxWidth);
        }
    }
}
