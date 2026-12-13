package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.balance.BodyPartMultipliersClient;
import com.tacz.guns.api.modifier.IAttachmentModifier;
import com.tacz.guns.client.gui.components.refit.GunPropertyDiagrams;
import com.tacz.guns.resource.modifier.AttachmentCacheProperty;
import com.tacz.guns.resource.modifier.custom.HeadShotModifier;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Replaces the native TaCZ refit headshot bar with synced absolute body-part multipliers. */
@Mixin(GunPropertyDiagrams.class)
public abstract class GunPropertyDiagramsMixin {
    private static final int PANEL_TEXT_WIDTH = 278;

    @Inject(method = "lambda$draw$2", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$replaceHeadshotDiagram(
            ItemStack gunItem,
            GunData gunData,
            AttachmentCacheProperty cacheProperty,
            int barStartX,
            int barMaxWidth,
            int barEndX,
            GuiGraphics graphics,
            Font font,
            int nameX,
            int[] yOffset,
            int textColor,
            int barBgColor,
            int barDefaultColor,
            int barPosColor,
            int barNegColor,
            int valueX,
            String id,
            IAttachmentModifier<?, ?> modifier,
            CallbackInfo ci) {
        if (!HeadShotModifier.ID.equals(id)) return;
        String text = BodyPartMultipliersClient.formatForItem(gunItem);
        int width = font.width(text);
        if (width > PANEL_TEXT_WIDTH && width > 0) {
            float scale = (float) PANEL_TEXT_WIDTH / (float) width;
            graphics.pose().pushPose();
            graphics.pose().translate(nameX, yOffset[0], 0);
            graphics.pose().scale(scale, 1f, 1f);
            graphics.drawString(font, text, 0, 0, textColor, false);
            graphics.pose().popPose();
        } else {
            graphics.drawString(font, text, nameX, yOffset[0], textColor, false);
        }
        yOffset[0] += 10;
        ci.cancel();
    }
}
