package com.lunares.blockfield.client.tacz;

import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.client.model.BedrockAnimatedModel;
import com.tacz.guns.client.model.bedrock.BedrockModel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Летящий снаряд рисовался позой руки из прошлого кадра: LR хранит одну BedrockAnimatedModel на тип
 * предмета, а путь сущности рисует её как есть (у LR это NONE, у дропов GROUND). В окне броска
 * «throw» ужимает кость «grenade» в 0 — настоящий снаряд невидим, видны лишь частицы огня.
 * Сбрасываем позу только для NONE/GROUND (сущности/дропы); рука, GUI, рамки, третье лицо и слоты не
 * трогаем.
 */
@Mixin(BedrockModel.class)
public abstract class ThrowableGroundPoseMixin {
    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void blockfield$cleanGroundPose(
            PoseStack pose,
            ItemDisplayContext mode,
            RenderType type,
            int light,
            int overlay,
            CallbackInfo ci) {
        if ((mode == ItemDisplayContext.NONE || mode == ItemDisplayContext.GROUND)
                && (Object) this instanceof BedrockAnimatedModel animated) {
            animated.cleanAnimationTransform();
        }
    }
}
