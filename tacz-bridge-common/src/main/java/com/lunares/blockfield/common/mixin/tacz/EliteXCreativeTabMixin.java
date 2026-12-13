package com.lunares.blockfield.common.mixin.tacz;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Replaces the bf12 bytecode patch on Elite X's creative tab in memory (T-505): drops the broken
 * {@code elitex:trs_bull} entry and renames {@code elitex:ak47x} to {@code elitex:ak47}.
 */
@Pseudo
@Mixin(targets = "com.argos.elitex.registeration.ModCreativeTabRegistry", remap = false)
public abstract class EliteXCreativeTabMixin {
    @Redirect(
            method = "lambda$static$1",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/class_1761$class_7704;method_45420(Lnet/minecraft/class_1799;)V"),
            remap = false)
    private static void blockfield$filterEliteXTab(CreativeModeTab.Output output, ItemStack stack) {
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData != null) {
            CompoundTag tag = customData.copyTag();
            String gunId = tag.getString("GunId");
            if ("elitex:trs_bull".equals(gunId)) return;
            if ("elitex:ak47x".equals(gunId)) {
                tag.putString("GunId", "elitex:ak47");
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
                stack.set(
                        DataComponents.CUSTOM_NAME,
                        Component.translatable("elitex.gun.ak47.name")
                                .withStyle(style -> style.withItalic(false)));
            }
        }
        output.accept(stack);
    }
}
