package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.compat.ar.ARCompat;
import com.tacz.guns.util.RenderHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Renders the watched teammate's own arms/skin when holding a TaCZ gun in first-person spectate.
 */
@Mixin(value = RenderHelper.class, remap = false)
public abstract class SpectatorTaczArmMixin {
    @Inject(method = "renderFirstPersonArm", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$spectatorTaczArm(
            LocalPlayer player,
            HumanoidArm hand,
            PoseStack matrixStack,
            int combinedLight,
            CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        AbstractClientPlayer target = BlockfieldClientBridges.host().spectatorWatchedPlayer(mc);
        if (target == null) return;
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        if (!(dispatcher.getRenderer(target) instanceof PlayerRenderer renderer)) return;
        MultiBufferSource buffer = mc.renderBuffers().bufferSource();
        if (ARCompat.shouldAccelerate()) {
            ARCompat.setRenderingLevel();
        }
        try {
            BlockfieldClientBridges.host()
                    .spectatorRenderPlayerArm(
                            renderer,
                            matrixStack,
                            buffer,
                            combinedLight,
                            target,
                            hand == HumanoidArm.RIGHT);
        } finally {
            if (ARCompat.shouldAccelerate()) {
                ARCompat.resetRenderingLevel();
            }
        }
        ci.cancel();
    }
}
