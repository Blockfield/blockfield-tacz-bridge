package com.lunares.blockfield.client.mixin.lrtactical;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.lunares.blockfield.client.render.HeldEquipmentMovement;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.grenade.GrenadeThrowSupport;
import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.client.model.BedrockAnimatedModel;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import com.tacz.guns.client.renderer.item.AnimateGeoItemRenderer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.client.renderer.item.ThrowableItemRendererWrapper")
public abstract class LRThrowableMovementRenderMixin {
    @Unique private static Item blockfield$lastUsedItem;

    @WrapMethod(method = "renderFirstPerson", remap = false)
    private void blockfield$moveHeldThrowable(
            LocalPlayer player,
            ItemStack stack,
            ItemDisplayContext context,
            PoseStack pose,
            MultiBufferSource buffers,
            int light,
            float partialTick,
            Operation<Void> original) {
        if (player.isScoping() || GrenadeThrowSupport.kind(stack) != GrenadeThrowSupport.Kind.LR) {
            original.call(player, stack, context, pose, buffers, light, partialTick);
            return;
        }
        // Сразу после отпускания нативная анимация «throw» ещё ~130 мс везёт кость «grenade»,
        // а настоящий снаряд уже летит: в первом лице две бутылки. Прячем подделку, настоящий
        // снаряд и руки остаются. Только что брошенный предмет: смена слота в окне показывает
        // новый предмет сразу.
        if (player.isUsingItem()) blockfield$lastUsedItem = stack.getItem();
        boolean hideFake =
                stack.getItem() == blockfield$lastUsedItem
                        && BlockfieldClientBridges.host()
                                .updateLrThrownGrenadeHider(
                                        player.isUsingItem(), System.currentTimeMillis());
        BedrockPart fake = hideFake ? blockfield$grenadeBone(stack) : null;
        boolean fakeWasVisible = fake != null && fake.visible;
        if (fake != null) fake.visible = false;
        // Without shaders SBM creates this pose after vanilla's item-in-hand transforms.
        pose.pushPose();
        try {
            // Move the body and its gripping palm together above the bottom HUD.
            pose.translate(0, .10, 0);
            if (!player.isUsingItem()
                    && HeldEquipmentMovement.isIdle(
                            (AnimateGeoItemRenderer<?, ?>) (Object) this, stack)) {
                int side = context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND ? -1 : 1;
                HeldEquipmentMovement.apply(pose, player, partialTick, side);
            }
            original.call(player, stack, context, pose, buffers, light, partialTick);
        } finally {
            if (fake != null) fake.visible = fakeWasVisible;
            pose.popPose();
        }
    }

    @Unique
    private BedrockPart blockfield$grenadeBone(ItemStack stack) {
        Object model = ((AnimateGeoItemRenderer<?, ?>) (Object) this).getModel(stack);
        if (!(model instanceof BedrockAnimatedModel animated) || animated.getRootNode() == null)
            return null;
        return blockfield$findGrenade(animated.getRootNode());
    }

    @Unique
    private static BedrockPart blockfield$findGrenade(BedrockPart part) {
        if ("grenade".equals(part.name)) return part;
        for (BedrockPart child : part.children) {
            BedrockPart found = blockfield$findGrenade(child);
            if (found != null) return found;
        }
        return null;
    }
}
